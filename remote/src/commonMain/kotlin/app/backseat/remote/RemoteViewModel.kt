package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.protocol.ServerMessage
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.ble.BluetoothHint
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.Link
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class ConnectionStatus { Searching, Connected, NotConnected, VersionMismatch }

/** The link a [ConnectionStatus.Connected] remote uses. */
enum class Transport { WiFi, Bluetooth }

/** While not connected: what to tell about pairing this phone over Bluetooth. */
enum class PairingHint {
    /** A player is in reach over Bluetooth, this phone is not one of its remotes, pairing mode is closed. */
    PairThisPhone,

    /** Pairing is under way: the system's prompt may be up on both phones. */
    Pairing,
}

data class RemoteUiState(
    val status: ConnectionStatus = ConnectionStatus.Searching,
    val player: PlayerState? = null,
    val library: LibraryResponse? = null,
    /** The link in use; meaningful only while [ConnectionStatus.Connected]. */
    val transport: Transport = Transport.WiFi,
    /** Only while [ConnectionStatus.Searching] or [ConnectionStatus.NotConnected]. */
    val pairing: PairingHint? = null,
)

/**
 * Finds the Android, keeps links to it, and shows only what it reports: [send] never changes [ui].
 *
 * Two links are looked for at once: Wi-Fi (as before) and, with [bluetooth], Bluetooth. Each runs on
 * its own; the one *in use* is Wi-Fi whenever Wi-Fi has a matching state, otherwise Bluetooth when it
 * has one. So whichever answers first is used, Wi-Fi takes over as soon as it is there, and when Wi-Fi
 * drops while Bluetooth is up, Bluetooth is used at once, without passing through "not connected".
 * [ui] shows the state last reported on the link in use, and nothing else; [send] goes to that link
 * only, so a command is never sent twice, and one queued on a link that ends is dropped with it.
 *
 * [scope] must be confined to one thread (the UI thread) and [start], [stop] and [send] must be
 * called on that thread: the state below is plain fields, safe only because nothing runs in
 * parallel. All work runs on [scope]; nothing blocks.
 *
 * A link that sends nothing at all (no state, no error frame; over Bluetooth, no fragment) for
 * [silenceTimeoutMs] is treated as closed: the Android sends its state at least every couple of
 * seconds, and a dead Android sends no FIN.
 *
 * The library is fetched over the link in use when its revision changes (a new Wi-Fi link fetches it
 * afresh; Bluetooth, which is slow, only when the revision is not the one shown). Thumbnails and the
 * camera picture ([cameraFrame], over a second socket of its own, [CameraLink]) exist on Wi-Fi only.
 */
class RemoteViewModel(
    private val connector: Connector,
    private val discovery: Discovery,
    private val hostStore: HostStore,
    private val scope: CoroutineScope,
    private val silenceTimeoutMs: Long = 6_000,
    private val bluetooth: BluetoothFinder? = null,
) {
    private val _ui = MutableStateFlow(RemoteUiState())
    val ui: StateFlow<RemoteUiState> = _ui.asStateFlow()

    private val _host = MutableStateFlow<String?>(null)

    /** The connected Android, for thumbnails; `null` unless [ConnectionStatus.Connected] over Wi-Fi. */
    val host: String? get() = _host.value

    private val camera = CameraLink(connector)

    /**
     * The newest camera frame (raw JPEG) while [ConnectionStatus.Connected] over Wi-Fi and the Android
     * reports the camera on; `null` otherwise, before the first frame, and when frames stopped coming.
     * See [CameraLink].
     */
    val cameraFrame: StateFlow<ByteArray?> = camera.frame

    private var job: Job? = null
    private var cameraJob: Job? = null

    /** What one start() .. stop() knows; coroutines of an older run hold their own and change nothing. */
    private var run: Run? = null

    /** One link's part: set while its link is being served. */
    private class Slot(val transport: Transport) {
        /** The last matching state on this link; null before the first, and while mismatched. */
        var player: PlayerState? = null
        var mismatch = false
        var outbox: Channel<Command>? = null
        var host: String? = null
        var fetch: (suspend () -> LibraryResponse?)? = null
        var scope: CoroutineScope? = null

        fun clear() {
            player = null
            mismatch = false
            outbox = null
            host = null
            fetch = null
            scope = null
        }
    }

    private class Run {
        val wifi = Slot(Transport.WiFi)
        val ble = Slot(Transport.Bluetooth)

        /** Wi-Fi attempts that failed in a row (no first `State`). */
        var wifiFailed = 0
        var hint: BluetoothHint? = null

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
    }

    fun start() {
        if (job != null) return
        val run = Run().also { this.run = it }
        _ui.update { RemoteUiState(library = it.library) }
        job = scope.launch {
            launch { wifiLoop(run) }
            bluetooth?.let { finder -> launch { bluetoothLoop(run, finder) } }
        }
        // A job of its own, beside the control loop: nothing on the camera's path can end or delay that.
        cameraJob = scope.launch { camera.follow(cameraHost()) }
    }

    fun stop() {
        val running = job ?: return
        job = null
        run = null
        running.cancel()
        cameraJob?.cancel()
        cameraJob = null
        camera.clear()
        _host.value = null
        _ui.update { RemoteUiState(library = it.library) }
    }

    /** Does nothing unless [ConnectionStatus.Connected]; goes over the link in use. */
    fun send(command: Command) {
        if (_ui.value.status != ConnectionStatus.Connected) return
        run?.inUse()?.outbox?.trySend(command)
    }

    /** The host whose camera to show: only while connected over Wi-Fi and the Android reports the camera on. */
    private fun cameraHost(): Flow<String?> = combine(_ui, _host) { ui, host ->
        host.takeIf { ui.status == ConnectionStatus.Connected && ui.player?.cameraOn == true }
    }

    /** Null without a Wi-Fi link: there are no thumbnails over Bluetooth. */
    suspend fun thumb(videoId: String): ByteArray? {
        val h = host ?: return null
        return connector.thumb(h, videoId)
    }

    /** Shows what [run] knows, unless it is no longer the current run; then makes sure of the library. */
    private fun publish(run: Run) {
        if (run !== this.run) return
        val use = run.inUse()
        _host.value = run.wifi.host.takeIf { use === run.wifi }
        _ui.update { old ->
            when {
                use != null -> RemoteUiState(ConnectionStatus.Connected, use.player, old.library, use.transport)
                run.wifi.mismatch || run.ble.mismatch || run.hint == BluetoothHint.VersionMismatch ->
                    RemoteUiState(ConnectionStatus.VersionMismatch, null, old.library)
                else -> RemoteUiState(
                    status = if (run.wifiFailed >= MAX_FAILED_ATTEMPTS) ConnectionStatus.NotConnected else ConnectionStatus.Searching,
                    library = old.library,
                    pairing = when (run.hint) {
                        BluetoothHint.Pairing -> PairingHint.Pairing
                        // Not before Wi-Fi had its first try, which usually wins: no hint flashing up at every start.
                        BluetoothHint.PairThisPhone -> PairingHint.PairThisPhone.takeIf { run.wifiFailed > 0 }
                        else -> null
                    },
                )
            }
        }
        checkLibrary(run)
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
     * One attempt after another: find, open, serve until the link ends. An attempt that does not
     * reach a first `State` counts as failed; three failed in a row mean [ConnectionStatus.NotConnected]
     * (unless Bluetooth is in use), and retrying goes on. A first `State` resets the count.
     */
    private suspend fun wifiLoop(run: Run) {
        var waits = 0 // the ladder: 1 s, 2 s, then 5 s; a first State starts it over
        while (true) {
            val gotState = try {
                val host = discovery.find(hostStore.lastHost)
                host != null && openAndServe(run, host)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false // whatever went wrong, it is one more failed attempt, never the end of retrying
            }
            if (gotState) {
                run.wifiFailed = 0
                waits = 0
            } else {
                run.wifiFailed++
            }
            publish(run)
            delay(retryDelayMs(waits++))
        }
    }

    /** Bluetooth links, one after another, for as long as this run lasts. */
    private suspend fun bluetoothLoop(run: Run, finder: BluetoothFinder) {
        while (true) {
            try {
                val link = finder.open { hint ->
                    run.hint = hint
                    publish(run)
                }
                serve(run, run.ble, link, host = null, fetch = { link.library() }, activity = link.activity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never the end of Bluetooth: tried again below.
            }
            publish(run)
            delay(BLUETOOTH_RETRY_MS)
        }
    }

    /** One socket's life. Returns true when the Android sent a matching state. */
    private suspend fun openAndServe(run: Run, host: String): Boolean {
        val link = withTimeoutOrNull(OPEN_TIMEOUT_MS) {
            try {
                connector.open(host)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        } ?: return false
        return serve(run, run.wifi, link, host, fetch = { connector.library(host) }, activity = emptyFlow())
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
                        if (message !is ServerMessage.State) return@collect
                        val state = message.state
                        if (state.protocolVersion != PROTOCOL_VERSION) {
                            slot.player = null
                            slot.outbox = null
                            slot.mismatch = true
                            publish(run)
                            return@collect
                        }
                        if (!gotState && slot.transport == Transport.WiFi) {
                            run.fetchedRevision = null // a new Wi-Fi link fetches the library afresh
                        }
                        gotState = true
                        slot.mismatch = false
                        if (slot.outbox == null) {
                            slot.outbox = commands
                            slot.host = host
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
    }
}
