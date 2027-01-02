package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.Found
import app.backseat.remote.nas.NasPanel
import app.backseat.remote.net.Link
import app.backseat.remote.net.NasLinkException
import app.backseat.remote.net.NotPairedException
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.pairing.PairingOffer
import app.backseat.remote.pairing.PairingStore
import app.backseat.remote.videos.SyncGate
import app.backseat.remote.videos.VideoSync
import app.backseat.remote.videos.syncGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

enum class ConnectionStatus { Searching, Connected, NotConnected, VersionMismatch }

/** The link a [ConnectionStatus.Connected] remote uses. */
enum class Transport { WiFi, Bluetooth }

/** While not connected: what to tell about pairing this phone. */
enum class PairingHint {
    /** A player is in reach, this phone is not one of its remotes (or no longer), and its pairing mode is closed. */
    PairThisPhone,

    /** As [PairThisPhone], with the player's pairing mode open: the code it shows can be entered ([RemoteViewModel.submitCode]). */
    EnterCode,

    /** A code is being tried, and after a right one until the link it made is up. */
    Pairing,
}

/** Why the last code tried did not pair; shown with the code entry. */
enum class CodeNote {
    /** The player's code was another one. */
    NoMatch,

    /** The exchange broke off before it was done. */
    NotFinished,
}

data class RemoteUiState(
    val status: ConnectionStatus = ConnectionStatus.Searching,
    val player: PlayerState? = null,
    val library: LibraryResponse? = null,
    /** The link in use; meaningful only while [ConnectionStatus.Connected]. */
    val transport: Transport = Transport.WiFi,
    /** Only while [ConnectionStatus.Searching] or [ConnectionStatus.NotConnected]. */
    val pairing: PairingHint? = null,
    /** Only with [pairing]: the outcome of the last code tried, until the next one or until there is nothing to pair with. */
    val codeNote: CodeNote? = null,
    /**
     * Raised by one each time a six-digit code has been dealt with: every outcome of a try, a try ended by
     * [RemoteViewModel.stop], and a code that was ignored because no offer is open. The code entry starts
     * empty with each new value, so it never depends on seeing the state between two tries.
     */
    val codeTries: Int = 0,
)

/**
 * Finds the Android, keeps links to it, and shows only what it reports: [send] never changes [ui].
 *
 * Two links are looked for at once: Wi-Fi and, with [bluetooth], Bluetooth. Each runs on its own; the
 * one *in use* is Wi-Fi whenever Wi-Fi has a matching state, otherwise Bluetooth when it has one. So
 * whichever answers first is used, Wi-Fi takes over as soon as it is there, and when Wi-Fi drops while
 * Bluetooth is up, Bluetooth is used at once, without passing through "not connected". [ui] shows the
 * state last reported on the link in use, and nothing else; [send] goes to that link only, so a
 * command is never sent twice, and one queued on a link that ends is dropped with it.
 *
 * Only paired remotes are served, over either link: the remote keeps one pairing in [pairings], and
 * opens a link with it only to the player whose id it holds, so with two players in reach its own wins
 * and no Hello ever goes to another. A player found without a pairing for it is offered for pairing, by
 * Wi-Fi (see [wifiAttempt]) and by Bluetooth (see [BluetoothFinder]); [submitCode] tries the code the
 * parent read on the player with the open offer, Wi-Fi's first, introducing this remote as [name]. A
 * pairing made over either link is used by both.
 *
 * [scope] must be confined to one thread (the UI thread) and [start], [stop], [send] and [submitCode]
 * must be called on that thread: the state below is plain fields, safe only because nothing runs in
 * parallel. All work runs on [scope]; nothing blocks.
 *
 * A link that sends nothing at all (no state, no error frame; over Bluetooth, no fragment) for
 * [silenceTimeoutMs] is treated as closed: the Android sends its state at least every couple of
 * seconds, and a dead Android sends no FIN.
 *
 * The library is fetched over the link in use when its revision changes (a new Wi-Fi link fetches it
 * afresh; Bluetooth, which is slow, only when the revision is not the one shown). Thumbnails ([thumb])
 * and the camera picture ([cameraFrame], over a second socket of its own, [CameraLink]) exist on
 * Wi-Fi only, and so does the sound of the car ([sound], [SoundLink]).
 *
 * An app that comes and goes calls [resume] and [pause]. With sound off that is [start] and [stop]. With
 * sound on, [pause] leaves the Wi-Fi link and the sound running, and ends the rest: nobody looks at the
 * picture (so the light in the car goes out), and Bluetooth carries no sound.
 */
class RemoteViewModel(
    private val connector: Connector,
    private val discovery: Discovery,
    private val hostStore: HostStore,
    private val pairings: PairingStore,
    private val name: String,
    private val scope: CoroutineScope,
    private val silenceTimeoutMs: Long = 6_000,
    private val bluetooth: BluetoothFinder? = null,
    /** This phone's speaker; without one there is no [sound]. */
    soundOutput: SoundOutput? = null,
    /** The videos on this phone and their copying from the player; without it there are none. */
    val videoSync: VideoSync? = null,
    private val log: (String) -> Unit = {},
) {
    private val _ui = MutableStateFlow(RemoteUiState())
    val ui: StateFlow<RemoteUiState> = _ui.asStateFlow()

    /** The Wi-Fi link in use, if it is the one in use. */
    private val _wifi = MutableStateFlow<WifiTarget?>(null)

    /** The connected Android, for thumbnails; `null` unless [ConnectionStatus.Connected] over Wi-Fi. */
    val host: String? get() = _wifi.value?.host

    private val camera = CameraLink(connector)
    private val offering = WifiOffering(connector, discovery, hostStore, pairings, name)

    /** The one thread of [scope]: [thumb] is called from elsewhere and reads the state below there. */
    private val confined: CoroutineContext = scope.coroutineContext[ContinuationInterceptor] ?: EmptyCoroutineContext

    /**
     * The newest camera frame (raw JPEG) while [ConnectionStatus.Connected] over Wi-Fi and the Android
     * reports the camera on; `null` otherwise, before the first frame, and when frames stopped coming.
     * See [CameraLink].
     */
    val cameraFrame: StateFlow<ByteArray?> = camera.frame

    private val soundLink = soundOutput?.let { SoundLink(connector, it) }

    /** The sound of the car, turned on with [setSound]; always null on a remote that has none. */
    val sound: StateFlow<SoundStatus?> = soundLink?.status ?: MutableStateFlow(null)

    /** False between [pause] and [resume] while the sound goes on. */
    private val inFront = MutableStateFlow(true)
    private var watchedWhenLeft = false

    /** Brings the picture back after [resume], once there is a connection. */
    private var returning: Job? = null

    private var job: Job? = null
    private var cameraJob: Job? = null

    /** Set while sound is turned on; [soundEnding] is the last one turned off, which may still be ending. */
    private var soundJob: Job? = null
    private var soundEnding: Job? = null

    /** What one start() .. stop() knows; coroutines of an older run hold their own and change nothing. */
    private var run: Run? = null

    /** Counted into [RemoteUiState.codeTries]; kept across runs so the count never goes back. */
    private var codeTries = 0

    /** One link's part: set while its link is being served. */
    private class Slot(val transport: Transport) {
        /** The last matching state on this link; null before the first, and while mismatched. */
        var player: PlayerState? = null
        var mismatch = false
        var outbox: Channel<Command>? = null
        var host: String? = null
        var link: Link? = null
        var pairing: Pairing? = null
        var fetch: (suspend () -> LibraryResponse?)? = null
        var scope: CoroutineScope? = null

        fun clear() {
            player = null
            mismatch = false
            outbox = null
            host = null
            link = null
            pairing = null
            fetch = null
            scope = null
        }
    }

    private class Run(val scope: CoroutineScope) {
        val wifi = Slot(Transport.WiFi)
        val ble = Slot(Transport.Bluetooth)

        /** Wi-Fi attempts that failed in a row (no first `State`). */
        var wifiFailed = 0

        /** The last player found over Wi-Fi speaks another version. */
        var wifiMismatch = false

        /** The player found over Bluetooth speaks another link or protocol version. */
        var bleMismatch = false

        /** Each link's offer while it has one. */
        var wifiOffer: PairingOffer? = null
        var bleOffer: PairingOffer? = null

        /** The stored pairing the player refused this run: tried again only now and then ([WifiOffering]). */
        var refused: Pairing? = null

        /** A code being tried. */
        var pairingJob: Job? = null

        /**
         * A code just paired over this link and its link is being opened: "Pairing…" stays until that
         * ends. Cleared by the first state on either link, and by what ends the connect on the link the
         * code went over. Wi-Fi: an open that fails or is refused (one with an earlier pairing, still under
         * way when the code paired, does not count: the new one is opened at once), an offer shown, and the
         * end of every attempt. Bluetooth: any offer event of the finder's after the code (an offer again
         * means the player refused it; null, that the connection ended), and the end of its link. So it is
         * never left on with nothing under way, and the other link's own ups and downs do not end it.
         */
        var paired: Transport? = null
        var note: CodeNote? = null

        /** Callers of [thumb] wait here for their turn, one request on the link at a time. */
        val thumbTurn = Mutex()

        /** The revision whose library is shown; set only once its fetch succeeded. */
        var fetchedRevision: Int? = null

        /** The revision being fetched (and retried until it succeeds), and over which link. */
        var fetchingRevision: Int? = null
        var fetchingSlot: Slot? = null
        var libraryJob: Job? = null

        fun inUse(): Slot? = when {
            wifi.player != null -> wifi
            ble.player != null -> ble
            else -> null
        }

        /** Wi-Fi's first, so a code goes to Wi-Fi's offer when both are open. */
        fun offers(): List<PairingOffer> = listOfNotNull(wifiOffer, bleOffer)
    }

    /** The shows the player fetches from a NAS; asked over Wi-Fi only. */
    val nas = NasPanel { _wifi.value?.let { connector.nas(it.host, it.pairing) } ?: throw NasLinkException("no Wi-Fi link") }

    fun start() {
        if (job != null) return
        val runJob = Job(scope.coroutineContext[Job])
        val run = Run(CoroutineScope(scope.coroutineContext + runJob)).also { this.run = it }
        job = runJob
        _ui.update { RemoteUiState(library = it.library, codeTries = codeTries) }
        run.scope.launch { wifiLoop(run) }
        bluetooth?.let { finder -> run.scope.launch { inFront.collectLatest { if (it) bluetoothLoop(run, finder) } } }
        // A job of its own, beside the control loop: nothing on the camera's path can end or delay that.
        cameraJob = scope.launch { camera.follow(cameraTarget()) }
        videoSync?.let { sync ->
            run.scope.launch { sync.phone.tryRefresh() }
            run.scope.launch {
                inFront.collectLatest { if (it) sync.run(syncGates(sync), _ui.map { ui -> ui.player?.libraryRevision }) }
            }
        }
    }

    /** Looked at again every [POWER_CHECK_MS] for this phone's battery, otherwise whenever something changes. */
    private fun syncGates(sync: VideoSync): Flow<SyncGate> {
        val powered = flow {
            while (true) {
                emit(sync.powered())
                delay(POWER_CHECK_MS)
            }
        }
        return combine(_ui, _wifi, sound, sync.now, powered) { ui, wifi, sound, now, power ->
            syncGate(ui.player, wifi, listening = sound != null && sound != SoundStatus.Off, hotspotToo = now, powered = power)
        }
    }

    /** Ends everything this run started, a code being tried included. */
    fun stop() {
        endSound()
        inFront.value = true
        val running = job ?: return
        if (run?.pairingJob != null || run?.paired != null) codeTries++
        job = null
        run = null
        running.cancel()
        cameraJob?.cancel()
        cameraJob = null
        camera.clear()
        _wifi.value = null
        _ui.update { RemoteUiState(library = it.library, codeTries = codeTries) }
    }

    /**
     * The app came to the front. After a [pause] that left the sound on, the picture comes back if it was
     * watched then, or the child sleeps: the player turned its camera off when nobody watched.
     */
    fun resume() {
        val wasAway = !inFront.value
        inFront.value = true
        start()
        if (!wasAway) return
        returning = run?.scope?.launch {
            val player = _ui.mapNotNull { it.player }.first() // the connection may only just be coming back
            if (!player.cameraOn && (watchedWhenLeft || player.sleeping)) send(Command.SetCamera(true))
            watchedWhenLeft = false
        }
    }

    /** The app left the front, or the phone was locked: with sound on only the sound goes on, otherwise nothing. */
    fun pause() {
        if (soundJob == null) return stop()
        returning?.cancel()
        // Without a connection now, what was seen when the app was left before still holds.
        _ui.value.player?.let { watchedWhenLeft = it.cameraOn }
        inFront.value = false
    }

    /**
     * Turns the sound of the car on or off; on only while started. It stays on through lost connections
     * until turned off or [stop]. Turned off after [pause], nothing is left to run for: everything stops.
     */
    fun setSound(on: Boolean) {
        val link = soundLink ?: return
        if (!on) {
            endSound()
            if (!inFront.value) stop()
        } else if (soundJob == null && job != null) {
            val before = soundEnding
            soundJob = scope.launch {
                before?.join() // the speaker is stopped before it is started again
                link.listen(_wifi)
            }
        }
    }

    private fun endSound() {
        soundEnding = soundJob?.also { it.cancel() } ?: soundEnding
        soundJob = null
    }

    /** Does nothing unless [ConnectionStatus.Connected]; goes over the link in use. */
    fun send(command: Command) {
        if (_ui.value.status != ConnectionStatus.Connected) return
        run?.inUse()?.outbox?.trySend(command)
    }

    /**
     * Tries [code] with the open offer (Wi-Fi's first). Ignored unless [code] is six digits and an
     * offer is open, and while another code is being tried. A pairing it makes replaces the stored one
     * and is connected with at once.
     */
    fun submitCode(code: String) {
        val run = run ?: return
        if (!PairingWire.isCode(code) || run.pairingJob != null) return // a try under way owns the entry
        val offer = run.offers().firstOrNull { it.open }
        if (offer == null) {
            codeTries++ // nothing to try it with: the entry must not keep the digits
            publish(run)
            return
        }
        val over = if (offer === run.wifiOffer) Transport.WiFi else Transport.Bluetooth
        run.note = null
        run.pairingJob = run.scope.launch {
            var madePairing = false
            // Called once the pairing may be used (see `PairingOffer.pair`), even when this is being cancelled
            // (the app leaving the screen): the player may have kept this remote, so it must be kept here.
            fun keep(made: Pairing) {
                if (madePairing) return
                madePairing = true // the entry stays as it is until the connect after it ends
                pairings.pairing = made // replaces any other; the offer then connects with it
                run.paired = over
            }
            try {
                val outcome = try {
                    offer.pair(code, ::keep)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    PairOutcome.Failed
                }
                when (outcome) {
                    is PairOutcome.Paired -> keep(outcome.pairing) // kept through `keep` already
                    PairOutcome.WrongCode -> run.note = CodeNote.NoMatch
                    PairOutcome.Failed -> run.note = CodeNote.NotFinished
                    PairOutcome.Closed -> Unit
                }
            } finally {
                run.pairingJob = null
                if (!madePairing && run === this@RemoteViewModel.run) codeTries++
                publish(run)
            }
        }
        publish(run)
    }

    /** The camera to show: only in front, while connected over Wi-Fi and the Android reports the camera on. */
    private fun cameraTarget(): Flow<WifiTarget?> = combine(_ui, _wifi, inFront) { ui, wifi, inFront ->
        wifi.takeIf { inFront && ui.status == ConnectionStatus.Connected && ui.player?.cameraOn == true }
    }

    /**
     * The picture of [videoId], over the Wi-Fi link in use; null without one (there are none over
     * Bluetooth). The link asks for one at a time, so callers wait for their turn, in order; one that
     * is cancelled while it waits leaves the queue at once. A request already sent runs to its answer
     * (at most the link's thumbnail timeout) even when its caller gives up: a message cut off half sent
     * would end the link, and it keeps the next caller waiting only that long.
     */
    suspend fun thumb(videoId: String): ByteArray? = withContext(confined) {
        val run = run ?: return@withContext null
        run.thumbTurn.withLock {
            // Looked up when this caller's turn comes: the link in use then.
            val slot = run.inUse()?.takeIf { it === run.wifi && run === this@RemoteViewModel.run } ?: return@withLock null
            val link = slot.link ?: return@withLock null
            val linkScope = slot.scope ?: return@withLock null
            val request = linkScope.async { link.thumb(videoId) }
            try {
                request.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                null // the link ended
            } finally {
                withContext(NonCancellable) { request.join() }
            }
        }
    }

    /** Shows what [run] knows, unless it is no longer the current run; then makes sure of the library. */
    private fun publish(run: Run) {
        if (run !== this.run) return
        val use = run.inUse()
        _wifi.value = if (use === run.wifi) WifiTarget(run.wifi.host!!, run.wifi.pairing!!) else null
        _ui.update { old ->
            when {
                use != null -> RemoteUiState(ConnectionStatus.Connected, use.player, old.library, use.transport, codeTries = codeTries)
                run.wifiMismatch || run.wifi.mismatch || run.ble.mismatch || run.bleMismatch ->
                    RemoteUiState(ConnectionStatus.VersionMismatch, null, old.library, codeTries = codeTries)
                else -> {
                    val pairing = pairingHint(run)
                    RemoteUiState(
                        status = if (run.wifiFailed >= MAX_FAILED_ATTEMPTS) ConnectionStatus.NotConnected else ConnectionStatus.Searching,
                        library = old.library,
                        pairing = pairing,
                        codeNote = run.note.takeIf { pairing != null },
                        codeTries = codeTries,
                    )
                }
            }
        }
        checkLibrary(run)
    }

    private fun pairingHint(run: Run): PairingHint? = when {
        run.pairingJob != null || run.paired != null -> PairingHint.Pairing
        run.offers().any { it.open } -> PairingHint.EnterCode
        run.wifiOffer != null -> PairingHint.PairThisPhone
        // Bluetooth's alone, not before Wi-Fi had its first try, which usually wins: no hint flashing up at every start.
        run.bleOffer != null && run.wifiFailed > 0 -> PairingHint.PairThisPhone
        else -> null
    }

    /**
     * Starts fetching the library over the link in use when its revision is not the one shown and not
     * already being fetched over that link; a fetch over another link is given up.
     */
    private fun checkLibrary(run: Run) {
        val use = run.inUse() ?: return
        val revision = use.player?.libraryRevision ?: return
        if (revision == run.fetchedRevision) return
        if (revision == run.fetchingRevision && run.fetchingSlot === use) return
        val fetch = use.fetch ?: return
        val linkScope = use.scope ?: return
        run.libraryJob?.cancel()
        run.fetchingRevision = revision
        run.fetchingSlot = use
        // A child of the link's scope: retrying ends with the link, and with stop().
        run.libraryJob = linkScope.launch {
            val me = currentCoroutineContext().job
            try {
                var attempt = 0
                while (true) {
                    val library = fetch()
                    if (library != null) {
                        run.fetchedRevision = revision
                        if (run === this@RemoteViewModel.run) _ui.update { it.copy(library = library) }
                        return@launch
                    }
                    delay(libraryRetryDelayMs(attempt++))
                }
            } finally {
                if (run.libraryJob === me) {
                    run.fetchingRevision = null
                    run.fetchingSlot = null
                    run.libraryJob = null
                }
            }
        }
    }

    /**
     * One attempt after another, each a [wifiAttempt]. An attempt that does not reach a first `State`
     * counts as failed; three failed in a row mean [ConnectionStatus.NotConnected] (unless Bluetooth is
     * in use), and retrying goes on. A first `State` resets the count. A new pairing ends the wait
     * between attempts: it is connected with at once.
     */
    private suspend fun wifiLoop(run: Run) {
        var waits = 0 // the ladder: 1 s, 2 s, then 5 s; a first State starts it over
        while (true) {
            val gotState = try {
                wifiAttempt(run)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Whatever went wrong, it is one more failed attempt, never the end of retrying. Its kind
                // only: a message could carry what the player sent.
                log("wifi: an attempt ended on ${e::class.simpleName}")
                false
            } finally {
                clearPaired(run, Transport.WiFi)
                endOffer(run)
            }
            if (gotState) {
                run.wifiFailed = 0
                waits = 0
            } else {
                run.wifiFailed++
            }
            publish(run)
            val before = pairings.pairing
            withTimeoutOrNull(retryDelayMs(waits++)) { pairings.current.first { it !== before } }
        }
    }

    /**
     * Finds a player (this remote's own first, see [Discovery.find]) and serves a link to it until the
     * link ends; true when it sent a matching state. A player of another version is a mismatch. With a
     * pairing for the player found, a link is opened with it; a player that says it does not know this
     * remote leaves the pairing stored (the answer is not authenticated, so anyone could fake it) but
     * counts as not paired with for this run. Without a pairing that may be used, the player is offered
     * for pairing ([WifiOffering.offer]) until it is gone, a pairing for it is made, or a pairing may be
     * tried again.
     */
    private suspend fun wifiAttempt(run: Run): Boolean {
        var found = discovery.find(hostStore.lastHost, pairings.pairing?.playerId)
        var retry = false
        while (true) {
            run.wifiMismatch = found != null && found.info.protocol != PROTOCOL_VERSION
            if (found == null || run.wifiMismatch) return false
            val pairing = pairings.pairing
            // Never a Hello to a player whose id is not the pairing's.
            if (pairing != null && pairing.playerId == found.info.player && (pairing !== run.refused || retry)) {
                val opened = openLink(found.host, pairing)
                if (opened !is Opened.Up && pairings.pairing !== pairing) {
                    // A code paired while that open was under way: its outcome says nothing about the new
                    // pairing, which is tried at once, "Pairing…" staying.
                    retry = false
                    continue
                }
                if (opened !is Opened.Up) connectEnded(run, Transport.WiFi)
                when (opened) {
                    Opened.Failed -> return false
                    Opened.Refused -> run.refused = pairing
                    is Opened.Up -> {
                        if (run.refused === pairing) run.refused = null
                        endOffer(run)
                        val link = opened.link
                        return serve(run, run.wifi, link, found.host, pairing, fetch = { link.library() }, activity = emptyFlow())
                    }
                }
            }
            val next = offer(run, found)
            found = next.found
            retry = next.retry
        }
    }

    private sealed interface Opened {
        class Up(val link: Link) : Opened

        /** The player does not know this remote. */
        data object Refused : Opened

        /** No link: the connection or the handshake failed, or took too long. */
        data object Failed : Opened
    }

    private suspend fun openLink(host: String, pairing: Pairing): Opened {
        var link: Link? = null
        try {
            // Assigned inside, so a link that comes as the time runs out is still taken, never lost.
            withTimeoutOrNull(OPEN_TIMEOUT_MS) { link = connector.open(host, pairing) }
        } catch (e: NotPairedException) {
            return Opened.Refused
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("wifi: no link: ${e::class.simpleName}")
            return Opened.Failed
        }
        return link?.let { Opened.Up(it) } ?: Opened.Failed
    }

    /** Offers [found] for pairing through [offering], until the attempt can go on; see [WifiOffering.offer]. */
    private suspend fun offer(run: Run, found: Found): WifiOffering.Next {
        connectEnded(run, Transport.WiFi) // an offer means no link is being opened with a new pairing
        return offering.offer(found, show = { showOffer(run, it) }, codeUnderWay = { run.pairingJob != null }).also {
            // The offer stays shown when the attempt goes on with the same player, so it does not flicker.
            if (it.found?.host != found.host) endOffer(run)
        }
    }

    /** The link a code just made over [over] is no longer being opened: "Pairing…" goes. */
    private fun connectEnded(run: Run, over: Transport) {
        if (run.paired != over) return
        clearPaired(run, over)
        publish(run)
    }

    /**
     * The one place the "paired, connecting" flag goes: the try that made it is only now finished with.
     * Only when the code went over [over]; null clears it whichever link it went over (a link is up).
     */
    private fun clearPaired(run: Run, over: Transport?) {
        val paired = run.paired ?: return
        if (over != null && over != paired) return
        run.paired = null
        if (run === this.run) codeTries++
    }

    private fun showOffer(run: Run, offer: PairingOffer) {
        run.wifiOffer = offer
        publish(run)
    }

    /** No offer any more: its note goes with it. */
    private fun endOffer(run: Run) {
        if (run.wifiOffer == null) return
        run.wifiOffer = null
        if (run.offers().isEmpty()) run.note = null
        publish(run)
    }

    /**
     * Bluetooth's offer changed ([BluetoothFinder.open]). After a code paired over Bluetooth the finder
     * withdraws the offer at once, before the code's outcome is even known here; any offer event after
     * that ends the connect: an offer again (the player refused the new pairing), or null, the connection
     * ended (a link coming up is told by its first state instead).
     */
    private fun showBleOffer(run: Run, offer: PairingOffer?) {
        run.bleOffer = offer
        if (run.offers().isEmpty()) run.note = null
        clearPaired(run, Transport.Bluetooth)
        publish(run)
    }

    /** Bluetooth links, one after another, until the app is left or this run ends; nothing of them is shown after that. */
    private suspend fun bluetoothLoop(run: Run, finder: BluetoothFinder) {
        try {
            bluetoothLinks(run, finder)
        } finally {
            run.bleMismatch = false
            run.bleOffer = null
            publish(run)
        }
    }

    private suspend fun bluetoothLinks(run: Run, finder: BluetoothFinder): Nothing {
        while (true) {
            try {
                val opened = finder.open(
                    onMismatch = { mismatch ->
                        run.bleMismatch = mismatch
                        publish(run)
                    },
                    onOffer = { showBleOffer(run, it) },
                )
                val link = opened.link
                serve(run, run.ble, link, host = null, pairing = null, fetch = { link.library() }, activity = opened.activity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("ble: the link ended on ${e::class.simpleName}") // never the end of Bluetooth: tried again below
            } finally {
                clearPaired(run, Transport.Bluetooth) // a link that ended before its first state, say
            }
            publish(run)
            delay(BLUETOOTH_RETRY_MS)
        }
    }

    /**
     * Serves [link] in [slot] until it ends: its states are shown while it is the link in use, commands
     * go to it while it is. [activity] keeps the link alive like a message does. Returns true when the
     * Android sent a matching state.
     */
    @OptIn(DelicateCoroutinesApi::class) // CoroutineStart.ATOMIC, see below
    private suspend fun serve(
        run: Run,
        slot: Slot,
        link: Link,
        host: String?,
        pairing: Pairing?,
        fetch: suspend () -> LibraryResponse?,
        activity: Flow<Unit>,
    ): Boolean {
        val commands = Channel<Command>(Channel.UNLIMITED)
        var gotState = false
        try {
            coroutineScope {
                var watchdog: Job? = null
                lateinit var reader: Job
                fun arm() {
                    watchdog?.cancel()
                    watchdog = launch {
                        delay(silenceTimeoutMs)
                        reader.cancel() // closes the link
                    }
                }
                // First, and ATOMIC: a link that is open must be collected (which is what closes it)
                // even when this is cancelled before the reader ever got to run.
                reader = launch(start = CoroutineStart.ATOMIC) {
                    link.messages.collect { message ->
                        arm()
                        if (message !is Reply.State) return@collect
                        val state = message.state
                        if (state.protocolVersion != PROTOCOL_VERSION) {
                            slot.player = null
                            slot.outbox = null
                            slot.mismatch = true
                            publish(run)
                            return@collect
                        }
                        if (!gotState) {
                            // A new Wi-Fi link fetches the library afresh.
                            if (slot.transport == Transport.WiFi) run.fetchedRevision = null
                            clearPaired(run, over = null) // a link is up: whatever a code was connecting to, it is done
                        }
                        gotState = true
                        slot.mismatch = false
                        if (slot.outbox == null) {
                            slot.outbox = commands
                            slot.host = host
                            slot.link = link
                            slot.pairing = pairing
                            slot.fetch = fetch
                            slot.scope = this@coroutineScope
                            if (host != null && hostStore.lastHost != host) hostStore.lastHost = host
                        }
                        slot.player = state
                        publish(run)
                    }
                }
                launch { activity.collect { arm() } }
                launch {
                    for (command in commands) link.send(command)
                }
                arm() // a link that never sends anything is silent too
                reader.join()
                // The link is closed: stop the watchdog, the sender and any library fetch still running.
                coroutineContext.cancelChildren()
            }
        } finally {
            commands.close()
            slot.clear()
        }
        return gotState
    }

    /** Between tries of a failed library fetch while connected: 1 s, 2 s, then every 5 s. */
    private fun libraryRetryDelayMs(attempt: Int): Long = when (attempt) {
        0 -> 1_000L
        1 -> 2_000L
        else -> 5_000L
    }

    private fun retryDelayMs(step: Int): Long = when (step) {
        0 -> 1_000L
        1 -> 2_000L
        else -> 5_000L
    }

    private companion object {
        const val MAX_FAILED_ATTEMPTS = 3
        const val OPEN_TIMEOUT_MS = 3_000L
        const val BLUETOOTH_RETRY_MS = 1_000L
        const val POWER_CHECK_MS = 30_000L
    }
}
