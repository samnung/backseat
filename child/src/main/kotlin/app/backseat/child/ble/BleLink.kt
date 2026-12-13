package app.backseat.child.ble

import app.backseat.child.core.CarController
import app.backseat.child.core.Source
import app.backseat.child.core.StateStore
import app.backseat.protocol.BLE_MAX_MESSAGE_BYTES
import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleInfo
import app.backseat.protocol.BleReply
import app.backseat.protocol.BleRequest
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The player's side of the Bluetooth link (see `app.backseat.protocol.Ble.kt`), over a [BlePort].
 * No android.* here, so it runs in plain JVM tests.
 *
 * **Who may do anything.** A write to "to player" or a subscription to "from player" is served only
 * when the phone is bonded with this one *and* on the allow-list ([remotes]), which only a parent adds
 * to, by opening pairing mode ([openPairing]): for [pairingWindow], or until one phone has been added,
 * the first bonded phone that writes or subscribes is added. Anything else is answered with an
 * authorization failure, sent nothing, and nothing is kept for that phone: a pairing dialog accepted on
 * the player by mistake gives a stranger a bond, never control.
 *
 * **Sessions.** Each subscribed phone has its own coroutine that sends the full state at once, then the
 * newest state whenever it changes, and the current one after [heartbeat] without anything sent: a
 * slow link skips states in between and never builds a backlog (as `RemoteServer` does over Wi-Fi).
 * Replies (the library, errors) go before the next state. Each message goes out whole, one fragment at
 * a time, each only once the last one was sent; a fragment that cannot be sent is tried again a few
 * times, and then, or after [sentTimeout] without word, the phone is disconnected (the framing cannot
 * give up on a message part-way). Commands go to [CarController.handle] as [Source.Remote], so Wi-Fi
 * and Bluetooth remotes are equals and the last command wins.
 *
 * A Bluetooth remote has no camera picture: subscribing neither brings the camera back during Sleep
 * (as a Wi-Fi remote connecting does, [CarController.onRemoteConnected]) nor counts as a camera watcher.
 *
 * Everything runs in [scope], which must run one coroutine at a time (one thread, or
 * `limitedParallelism(1)`): the maps below are only touched there. The public calls and the port's
 * events only queue work, and may come from any thread.
 */
class BleLink(
    private val port: BlePort,
    private val controller: CarController,
    private val store: StateStore,
    private val scope: CoroutineScope,
    /** A monotonic clock in ms, for [pairingEndsAt] (the UI compares it with the same clock). */
    private val clock: () -> Long,
    /** The time of day in ms since the epoch, for [BluetoothRemote.addedAtMs]. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val heartbeat: Duration = 2.seconds,
    private val pairingWindow: Duration = 2.minutes,
    private val sentTimeout: Duration = 5.seconds,
    private val log: (String) -> Unit = {},
) {
    private val _remotes = MutableStateFlow(store.bluetoothRemotes)

    /** The allow-list, as stored; changes made through this class show here. */
    val remotes: StateFlow<List<BluetoothRemote>> = _remotes.asStateFlow()

    private val _pairingEndsAt = MutableStateFlow<Long?>(null)

    /** While pairing mode is open, when it closes on [clock]; null while closed. */
    val pairingEndsAt: StateFlow<Long?> = _pairingEndsAt.asStateFlow()

    private sealed interface Input {
        data class Event(val event: BleEvent) : Input
        data object OpenPairing : Input
        data object ClosePairing : Input
        data object Forget : Input
        data object Stop : Input
    }

    private val inbox = Channel<Input>(Channel.UNLIMITED)
    private var processor: Job? = null

    // Owned by the processing coroutine (see the class comment).
    /** Messages being put together, per allowed phone. */
    private val assemblers = mutableMapOf<String, BleFraming.Assembler>()
    private val sessions = mutableMapOf<String, Session>()
    private var pairingTimer: Job? = null

    /** Starts the port and serving. Call once. */
    fun start() {
        check(processor == null) { "already started" }
        publishInfo()
        processor = scope.launch {
            for (input in inbox) {
                try {
                    process(input)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("ble: ${e.javaClass.simpleName} on $input: ${e.message}")
                }
            }
        }
        port.start { inbox.trySend(Input.Event(it)) }
    }

    /** Stops the port and every session. */
    fun stop() {
        port.stop()
        inbox.trySend(Input.Stop)
    }

    /** Opens pairing mode for [pairingWindow] from now (again, if it was open). */
    fun openPairing() {
        inbox.trySend(Input.OpenPairing)
    }

    fun closePairing() {
        inbox.trySend(Input.ClosePairing)
    }

    /**
     * Empties the allow-list. A subscribed remote is sent `not_paired` and disconnected; the bond stays
     * (Android lets no app remove it), so the phone can be added again without a new pairing prompt.
     */
    fun forgetRemotes() {
        inbox.trySend(Input.Forget)
    }

    // ---------------------------------------------------------------------------------------------
    // Everything below runs only in the processing coroutine, or in sessions (also in [scope]).

    private fun process(input: Input) {
        when (input) {
            is Input.Event -> onEvent(input.event)
            Input.OpenPairing -> openPairingNow()
            Input.ClosePairing -> closePairingNow()
            Input.Forget -> forgetNow()
            Input.Stop -> {
                closePairingNow()
                dropAll()
                processor?.cancel()
            }
        }
    }

    private fun onEvent(event: BleEvent) {
        when (event) {
            is BleEvent.Connected -> drop(event.device) // nothing left over from a connection we missed the end of
            is BleEvent.Disconnected -> drop(event.device)
            is BleEvent.Written -> onWritten(event)
            is BleEvent.Subscribed -> onSubscribed(event)
            is BleEvent.NotificationSent -> sessions[event.device]?.sent?.trySend(event.ok)
            is BleEvent.FragmentSizeChanged -> Unit // read from the port for every message
            BleEvent.Stopped -> dropAll()
        }
    }

    private fun onWritten(event: BleEvent.Written) {
        val device = event.device
        if (!authorize(device)) {
            event.requestId?.let { port.answer(device, it, false) }
            return
        }
        event.requestId?.let { port.answer(device, it, true) }
        val assembler = assemblers.getOrPut(device) { BleFraming.Assembler() }
        val message = assembler.accept(event.fragment)
        if (message == null) {
            if (assembler.droppedTooLarge) reply(device, Outgoing.Reply(BleReply.Error(BleReply.Error.TOO_LARGE)))
            return
        }
        when (val request = BleCodec.decodeRequest(message)) {
            null -> reply(device, Outgoing.Reply(BleReply.Error(BleReply.Error.BAD_MESSAGE)))
            is BleRequest.Cmd -> controller.handle(request.command, Source.Remote)
            BleRequest.GetLibrary -> reply(device, Outgoing.Library)
        }
    }

    private fun onSubscribed(event: BleEvent.Subscribed) {
        val device = event.device
        if (!event.on) {
            event.requestId?.let { port.answer(device, it, true) }
            sessions.remove(device)?.job?.cancel()
            return
        }
        if (!authorize(device)) {
            event.requestId?.let { port.answer(device, it, false) }
            return
        }
        event.requestId?.let { port.answer(device, it, true) }
        sessions.remove(device)?.job?.cancel()
        val session = Session(device)
        sessions[device] = session
        session.job = scope.launch { session.run() }
        // Not controller.onRemoteConnected(): that gives a remote its camera picture back during Sleep,
        // and a Bluetooth remote cannot show one.
    }

    /** Queues [outgoing] for [device]'s session; without one (not subscribed) there is nobody to tell. */
    private fun reply(device: String, outgoing: Outgoing) {
        sessions[device]?.outbox?.trySend(outgoing)
    }

    /**
     * Bonded and on the allow-list; or bonded while pairing mode is open, and then it is added and
     * pairing mode ends.
     */
    private fun authorize(device: String): Boolean {
        if (!port.isBonded(device)) return false
        val known = store.bluetoothRemotes // the store is the truth; SharedPreferences reads are from memory
        if (known.any { it.address == device }) return true
        if (_pairingEndsAt.value == null) return false
        val added = known + BluetoothRemote(device, port.nameOf(device), wallClock())
        store.bluetoothRemotes = added
        _remotes.value = added
        log("ble: added $device")
        closePairingNow()
        return true
    }

    private fun openPairingNow() {
        pairingTimer?.cancel()
        _pairingEndsAt.value = clock() + pairingWindow.inWholeMilliseconds
        pairingTimer = scope.launch {
            delay(pairingWindow)
            inbox.trySend(Input.ClosePairing)
        }
        publishInfo()
    }

    private fun closePairingNow() {
        pairingTimer?.cancel()
        pairingTimer = null
        if (_pairingEndsAt.value == null) return
        _pairingEndsAt.value = null
        publishInfo()
    }

    private fun publishInfo() {
        port.setInfo(BleCodec.encode(BleInfo(pairing = _pairingEndsAt.value != null, player = "")))
    }

    private fun forgetNow() {
        store.bluetoothRemotes = emptyList()
        _remotes.value = emptyList()
        assemblers.clear()
        sessions.values.toList().forEach { it.sayGoodbye() }
    }

    /** Forgets everything about [device]: its half message and its session. */
    private fun drop(device: String) {
        assemblers.remove(device)
        sessions.remove(device)?.job?.cancel()
    }

    private fun dropAll() {
        assemblers.clear()
        sessions.values.forEach { it.job?.cancel() }
        sessions.clear()
    }

    private sealed interface Outgoing {
        data class Reply(val reply: BleReply) : Outgoing
        /** The library, read when it is its turn, so it is as fresh as can be. */
        data object Library : Outgoing
    }

    /** One subscribed phone. */
    private inner class Session(val device: String) {
        var job: Job? = null

        /** Saying goodbye: the session stays listed until that is done, for its notifications' outcomes. */
        private var leaving = false

        /** The outcome of each notification, as the port reports it. */
        val sent = Channel<Boolean>(Channel.CONFLATED)

        /** Replies waiting for their turn; a phone asking for more than this at once loses the extra ones. */
        val outbox = Channel<Outgoing>(OUTBOX)

        /** The only sender of this phone, for as long as it is subscribed. */
        @OptIn(ExperimentalCoroutinesApi::class)
        suspend fun run() {
            val states = Channel<PlayerState>(Channel.CONFLATED)
            val listener = scope.launch { controller.state.collect { states.send(it) } }
            try {
                while (true) {
                    val next = select {
                        outbox.onReceive { it }
                        states.onReceive { Outgoing.Reply(BleReply.State(it)) }
                        onTimeout(heartbeat) { Outgoing.Reply(BleReply.State(controller.state.value)) }
                    }
                    if (!send(next)) {
                        log("ble: cannot send to $device, disconnecting")
                        port.disconnect(device)
                        return
                    }
                }
            } finally {
                listener.cancel()
                if (!leaving && sessions[device] === this) sessions.remove(device)
            }
        }

        /** Replaces the session: sends `not_paired`, then disconnects. */
        fun sayGoodbye() {
            leaving = true
            job?.cancel()
            job = scope.launch {
                try {
                    send(Outgoing.Reply(BleReply.Error(BleReply.Error.NOT_PAIRED)))
                    port.disconnect(device)
                } finally {
                    if (sessions[device] === this@Session) sessions.remove(device)
                }
            }
        }

        /** Sends one message, whole; false if a fragment could not be sent. */
        private suspend fun send(outgoing: Outgoing): Boolean {
            val reply = when (outgoing) {
                is Outgoing.Reply -> outgoing.reply
                Outgoing.Library -> BleReply.Library(controller.library())
            }
            var bytes = BleCodec.encode(reply)
            if (bytes.size > BLE_MAX_MESSAGE_BYTES) {
                log("ble: a ${bytes.size}-byte ${reply::class.simpleName} is over the limit; sending too_large")
                bytes = BleCodec.encode(BleReply.Error(BleReply.Error.TOO_LARGE))
            }
            val size = port.fragmentSize(device).coerceIn(MIN_FRAGMENT, MAX_FRAGMENT)
            return BleFraming.split(bytes, size).all { sendFragment(it) }
        }

        /** Sends [fragment] and waits until it is out: tried [ATTEMPTS] times; false if it never went. */
        private suspend fun sendFragment(fragment: ByteArray): Boolean {
            repeat(ATTEMPTS) {
                while (sent.tryReceive().isSuccess) Unit // nothing from before counts for this one
                if (port.notify(device, fragment)) {
                    when (withTimeoutOrNull(sentTimeout) { sent.receive() }) {
                        true -> return true
                        null -> return false // no word at all: the link is stuck
                        false -> Unit
                    }
                }
                delay(RETRY_DELAY)
            }
            return false
        }
    }

    private companion object {
        const val OUTBOX = 8
        const val ATTEMPTS = 3
        val RETRY_DELAY = 100.milliseconds
        const val MIN_FRAGMENT = 20
        const val MAX_FRAGMENT = 512
    }
}
