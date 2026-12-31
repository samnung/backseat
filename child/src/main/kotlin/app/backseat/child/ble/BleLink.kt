package app.backseat.child.ble

import app.backseat.child.core.CarController
import app.backseat.child.core.Source
import app.backseat.child.pairing.PairedRemote
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.BLE_MAX_MESSAGE_BYTES
import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleInfo
import app.backseat.protocol.Codec
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.HandshakeWire
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.PlayerHandshake
import app.backseat.protocol.secure.SEAL_TAG_BYTES
import app.backseat.protocol.secure.SecureSession
import app.backseat.protocol.secure.constantTimeEquals
import app.backseat.protocol.thumbReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import app.backseat.protocol.secure.Channel as SessionChannel

/**
 * The player's side of the Bluetooth link (see `app.backseat.protocol.Ble.kt`), over a [BlePort].
 * No android.* here, so it runs in plain JVM tests.
 *
 * **Who may do anything.** Any phone may connect, and while this link holds it every write it makes is
 * answered with success, whatever it held: what a phone may do is decided by what it says, never by the
 * system's bond or by the answer. Only remotes paired with
 * a code (the [registry]) get a session, and only a session is sent the state or takes a command.
 * Before it has one, a phone is sent nothing but pairing answers (an exchange of the [desk]), Welcome
 * or NotPaired; a Ready that does not open, or a sealed message that does not, ends its connection
 * unanswered. A phone whose remote leaves the [registry], or is paired again with a new key, is
 * disconnected at once. Limits against a stranger: five refused handshakes on one connection, and four
 * phones connected without a session (a fifth pushes out the oldest idle one, see [makeRoom]). Only a
 * connection the port reported is served: what a phone writes after this link disconnected it, or on a
 * connection the port never reported, is dropped and answered with an error, so its system reports a
 * failed write and the remote connects again (Android's server may keep a connection it was asked to
 * drop).
 *
 * **Sending.** Nothing goes to a phone before it subscribes, and what it writes before then is
 * dropped. Each subscribed phone has its own coroutine that sends its messages one at a time, each one
 * whole, one fragment at a time, each only once the last one was sent; a fragment that cannot be sent
 * is tried again a few times, and then, or after [sentTimeout] without word, the phone is disconnected
 * (the framing cannot give up on a message part-way). With a session it sends the full state at once,
 * then the newest state whenever it changes, and the current one after [heartbeat] without anything
 * sent: a slow link skips states in between and never builds a backlog. Replies (the library, errors)
 * go before the next state. A message is sealed only when it is its turn to go out, so one that is
 * dropped or replaced never takes a number, and a retry sends the same sealed bytes again: the two
 * sides count the same messages. Commands go to [CarController.handle] as [Source.Remote], so Wi-Fi
 * and Bluetooth remotes are equals and the last command wins.
 *
 * A Bluetooth remote has no camera picture: a session neither brings the camera back during Sleep (as
 * a Wi-Fi remote connecting does, [CarController.onRemoteConnected]) nor counts as a camera watcher.
 *
 * Everything runs in [scope], which must run one coroutine at a time (one thread, or
 * `limitedParallelism(1)`): the phones below are only touched there. The public calls and the port's
 * events only queue work, and may come from any thread.
 */
class BleLink(
    private val port: BlePort,
    private val controller: CarController,
    private val registry: RemoteRegistry,
    private val desk: PairingDesk,
    private val scope: CoroutineScope,
    private val heartbeat: Duration = 2.seconds,
    private val sentTimeout: Duration = 5.seconds,
    private val log: (String) -> Unit = {},
    /** Called when a phone connects or writes, on the port's thread; see [app.backseat.child.power.StayAwake]. */
    private val asked: () -> Unit = {},
) {
    private val _sessions = MutableStateFlow(0)

    /** Phones in a session: paired remotes. */
    val sessions: StateFlow<Int> = _sessions.asStateFlow()

    private sealed interface Input {
        data class Event(val event: BleEvent) : Input
        data object Stop : Input
    }

    private val inbox = Channel<Input>(Channel.UNLIMITED)
    private var processor: Job? = null

    // Owned by the processing coroutine (see the class comment).
    private val phones = mutableMapOf<String, Phone>()

    /** Counts connections, to tell which phone came first. */
    private var connections = 0L

    /** Starts the port and serving. Call once. */
    fun start() {
        check(processor == null) { "already started" }
        publishInfo(desk.mode.value)
        processor = scope.launch {
            // Children of this one: they end with it.
            launch { desk.mode.collect { publishInfo(it) } }
            launch { registry.remotes.collect { dropRemoved(it) } }
            for (input in inbox) {
                try {
                    process(input)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Its kind only: a message could carry what a phone sent.
                    log("ble: ${e.javaClass.simpleName} on $input")
                }
            }
        }
        port.start {
            if (it is BleEvent.Connected || it is BleEvent.Written) asked()
            inbox.trySend(Input.Event(it))
        }
    }

    /** Stops the port and every phone's session and pairing exchange. */
    fun stop() {
        port.stop()
        inbox.trySend(Input.Stop)
    }

    // ---------------------------------------------------------------------------------------------
    // Everything below runs only in [scope]: the processing coroutine, the senders and the timers.

    private fun process(input: Input) {
        when (input) {
            is Input.Event -> onEvent(input.event)
            Input.Stop -> {
                dropAll()
                processor?.cancel()
            }
        }
    }

    private fun onEvent(event: BleEvent) {
        when (event) {
            is BleEvent.Connected -> {
                forget(event.device) // nothing left over from a connection we missed the end of
                phones[event.device] = Phone(event.device, connections++)
                makeRoom()
            }
            is BleEvent.Disconnected -> forget(event.device)
            is BleEvent.Written -> onWritten(event)
            is BleEvent.Subscribed -> onSubscribed(event)
            is BleEvent.NotificationSent -> phones[event.device]?.sent?.trySend(event.ok)
            is BleEvent.FragmentSizeChanged -> Unit // read from the port for every message
            BleEvent.Stopped -> dropAll()
        }
    }

    private fun publishInfo(mode: PairingMode) {
        port.setInfo(BleCodec.encode(BleInfo(pairing = mode is PairingMode.Open, player = registry.playerId)))
    }

    /**
     * Keeps at most [MAX_WITHOUT_SESSION] phones without a session. The oldest idle ones go first; one
     * that is pairing or in its handshake only when no idle one is left, so a stranger's connections
     * cannot push a parent's phone out of its exchange (which would cost the code). Only one exchange
     * runs at a time, but a handshake that waits is not only a paired remote's: a remote's id travels in
     * the clear in every Hello, so anyone who has seen one gets a Welcome and a 5 s wait with it (five
     * times on a connection, then again on a new one). Four such phones keep every new phone out for as
     * long as they keep at it, as a jammer in range could anyway.
     */
    private fun makeRoom() {
        val waiting = phones.values.filter { it.session == null }
        val over = waiting.size - MAX_WITHOUT_SESSION
        if (over <= 0) return
        waiting.sortedWith(compareBy<Phone> { it.isBusy }.thenBy { it.order }).take(over)
            .forEach { disconnect(it, "too many phones without a session") }
    }

    private fun onSubscribed(event: BleEvent.Subscribed) {
        // Only a connection the port reported: the rest of one this link ended, or one it never saw
        // begin, is refused, so the phone's system reports a failed write and the remote starts over
        // on a new connection (the port's disconnect may not have ended the old one).
        val phone = phones[event.device]
        event.requestId?.let { port.answer(event.device, it, ok = phone != null) }
        if (phone == null) return
        if (event.on) {
            phone.subscribe()
        } else {
            phone.unsubscribe()
            makeRoom()
        }
    }

    private fun onWritten(event: BleEvent.Written) {
        val phone = phones[event.device]
        event.requestId?.let { port.answer(event.device, it, ok = phone != null) } // as for a subscription
        if (phone == null) return
        if (!phone.subscribed) return // it could not be answered
        val message = phone.assembler.accept(event.fragment)
        if (message == null) {
            // The remote sealed it, and the player can never open it: the two would be out of step.
            if (phone.assembler.droppedTooLarge && phone.session != null) disconnect(phone, "a message over the limit")
            return
        }
        val session = phone.session
        val handshake = phone.handshake
        when {
            session != null -> onSealed(phone, session, message)
            handshake != null -> onReady(phone, handshake, message)
            HandshakeWire.isHandshake(message) -> onHello(phone, message)
            PairingWire.isPairing(message) -> onPairing(phone, message)
            else -> Unit // anything else is ignored before a session
        }
    }

    /** RemoteKey starts an exchange of the desk (ending this phone's last one); the rest go to the one running. */
    private fun onPairing(phone: Phone, message: ByteArray) {
        if (message[0].toInt() == PairingWire.REMOTE_KEY) {
            phone.endExchange()
            val begun = desk.begin()
            if (begun == null) {
                val reason = if (desk.mode.value is PairingMode.Open) PairingFailure.Busy else PairingFailure.Closed
                phone.queue(Outgoing.Plain(PairingWire.failed(reason)))
                return
            }
            phone.exchange = begun
            log("ble: ${phone.device} is pairing")
        }
        val exchange = phone.exchange ?: return
        exchange.receive(message).forEach { phone.queue(Outgoing.Plain(it)) }
        if (exchange.over) phone.endExchange()
    }

    private fun onHello(phone: Phone, message: ByteArray) {
        // The key the session would be made from, kept to notice when the registry no longer holds it.
        var key: ByteArray? = null
        val machine = PlayerHandshake(SessionChannel.Ble, { id -> registry.keyOf(id).also { key = it } })
        when (val answer = machine.receiveHello(message)) {
            is PlayerHandshake.Answer.Welcome -> {
                val handshake = Handshake(machine, checkNotNull(key))
                phone.handshake = handshake
                handshake.timer = scope.launch {
                    delay(HANDSHAKE_TIMEOUT)
                    if (phone.handshake === handshake) {
                        phone.handshake = null
                        refused(phone, "a handshake left unfinished")
                    }
                }
                phone.queue(Outgoing.Plain(answer.message))
            }
            is PlayerHandshake.Answer.NotPaired -> {
                if (!refused(phone, "not paired")) phone.queue(Outgoing.Plain(answer.message))
            }
            PlayerHandshake.Answer.Bad -> refused(phone, "a Hello it cannot read")
        }
    }

    /** Counts a refused handshake; true when it was one too many and [phone] is disconnected. */
    private fun refused(phone: Phone, why: String): Boolean {
        log("ble: ${phone.device}: $why")
        phone.refusals++
        if (phone.refusals < MAX_REFUSALS) return false
        disconnect(phone, "$MAX_REFUSALS refused handshakes")
        return true
    }

    /** The message after Welcome, whatever it is, is taken as Ready. */
    private fun onReady(phone: Phone, handshake: Handshake, message: ByteArray) {
        phone.handshake = null
        handshake.timer?.cancel()
        val secure = handshake.machine.receiveReady(message) ?: return disconnect(phone, "a wrong Ready")
        val session = Session(secure, checkNotNull(handshake.machine.remoteId), handshake.key)
        // Removed, or paired again with a new key, while its handshake ran: no session, not even for a moment.
        if (!session.isPairedIn(registry.remotes.value)) return disconnect(phone, "its remote was removed")
        phone.session = session
        log("ble: ${phone.device} is remote ${session.remoteId}")
        phone.began()
    }

    /** A request in a session: opened and handled as over Wi-Fi, but no camera and no pictures. */
    private fun onSealed(phone: Phone, session: Session, message: ByteArray) {
        val plain = session.secure.open(message) ?: return disconnect(phone, "a message that does not open")
        when (val request = Codec.decodeRequest(plain)) {
            null -> phone.queue(Outgoing.Sealed(Reply.Error(Reply.Error.BAD_MESSAGE)))
            is Request.Cmd -> controller.handle(request.command, Source.Remote)
            Request.GetLibrary -> phone.queue(Outgoing.Library)
            is Request.GetThumb -> phone.queue(Outgoing.Sealed(thumbReply(request.videoId, null)))
        }
    }

    private fun dropRemoved(remotes: List<PairedRemote>) {
        phones.values.filter { it.session?.isPairedIn(remotes) == false }
            .forEach { disconnect(it, "its remote ${it.session?.remoteId} was removed") }
    }

    private fun disconnect(phone: Phone, why: String) {
        if (phones[phone.device] !== phone) return // already gone; the address may be a new connection's now
        log("ble: disconnecting ${phone.device}: $why")
        forget(phone.device)
        port.disconnect(phone.device)
    }

    /** Forgets everything about [device]: its half message, its exchange, its handshake and its session. */
    private fun forget(device: String) {
        phones.remove(device)?.unsubscribe()
    }

    private fun dropAll() {
        phones.values.forEach { it.unsubscribe() }
        phones.clear()
    }

    private sealed interface Outgoing {
        /** Goes out as it is: a pairing answer, Welcome or NotPaired. */
        class Plain(val bytes: ByteArray) : Outgoing

        /** Sealed when it is its turn. */
        data class Sealed(val reply: Reply) : Outgoing

        /** The library, read and sealed when it is its turn, so it is as fresh as can be. */
        data object Library : Outgoing
    }

    /** A handshake answered with Welcome, waiting for Ready; made from [key]. */
    private class Handshake(val machine: PlayerHandshake, val key: ByteArray) {
        var timer: Job? = null
    }

    /** A session of [remoteId], made from [key]. */
    private class Session(val secure: SecureSession, val remoteId: String, private val key: ByteArray) {
        /** True while [remotes] holds this remote with the key the session was made from. */
        fun isPairedIn(remotes: List<PairedRemote>): Boolean =
            remotes.any { it.id == remoteId && constantTimeEquals(it.key, key) }
    }

    /** One connected phone; [order] tells which came first. */
    private inner class Phone(val device: String, val order: Long) {
        var subscribed = false
            private set
        var assembler = BleFraming.Assembler()
            private set
        var exchange: PairingDesk.Exchange? = null
        var handshake: Handshake? = null
        var session: Session? = null
            set(value) {
                val change = (if (value == null) 0 else 1) - (if (field == null) 0 else 1)
                field = value
                _sessions.update { it + change }
            }

        /** Refused handshakes on this connection; subscribing again does not undo them. */
        var refusals = 0

        /** In a pairing exchange that still runs, or waiting for its Ready. */
        val isBusy: Boolean get() = handshake != null || exchange?.over == false

        /** The outcome of each notification, as the port reports it. */
        val sent = Channel<Boolean>(Channel.CONFLATED)

        /** Messages waiting for their turn; a phone asking for more than this at once loses the extra ones. */
        private var outbox = Channel<Outgoing>(OUTBOX)

        /** Wakes the sender when the session begins; apart from [outbox], so a full one cannot lose it. */
        private var wake = Channel<Unit>(Channel.CONFLATED)
        private var sender: Job? = null

        fun subscribe() {
            if (subscribed) return
            subscribed = true
            assembler = BleFraming.Assembler()
            outbox = Channel(OUTBOX)
            wake = Channel(Channel.CONFLATED)
            sender = scope.launch { send() }
        }

        /** Ends everything on the connection but the connection itself: it starts over when it subscribes again. */
        fun unsubscribe() {
            subscribed = false
            endExchange()
            handshake?.timer?.cancel()
            handshake = null
            session = null
            sender?.cancel()
            sender = null
        }

        fun endExchange() {
            exchange?.end()
            exchange = null
        }

        fun queue(outgoing: Outgoing) {
            if (subscribed) outbox.trySend(outgoing)
        }

        /** The session has begun: the sender goes on to the state at once. */
        fun began() {
            wake.trySend(Unit)
        }

        /** The only sender of this phone, for as long as it is subscribed. */
        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun send() {
            val states = Channel<PlayerState>(Channel.CONFLATED)
            val listener = scope.launch { controller.state.collect { states.send(it) } }
            try {
                while (true) {
                    val next = if (session == null) {
                        select<Outgoing?> {
                            outbox.onReceive { it }
                            wake.onReceive { null }
                        }
                    } else {
                        select {
                            outbox.onReceive { it }
                            states.onReceive { Outgoing.Sealed(Reply.State(it)) }
                            onTimeout(heartbeat) { Outgoing.Sealed(Reply.State(controller.state.value)) }
                        }
                    }
                    val message = next?.let(::commit) ?: continue
                    if (!sendWhole(message)) {
                        disconnect(this, "cannot send to it")
                        return
                    }
                }
            } finally {
                listener.cancel()
            }
        }

        /**
         * The bytes of [outgoing], sealed now if it is for the session: from here on it goes out whole,
         * or the phone is disconnected. Null when there is nothing to send.
         */
        private fun commit(outgoing: Outgoing): ByteArray? = when (outgoing) {
            is Outgoing.Plain -> outgoing.bytes
            is Outgoing.Sealed -> seal(outgoing.reply)
            Outgoing.Library -> seal(Reply.Library(controller.library()))
        }

        private fun seal(reply: Reply): ByteArray? {
            val session = session ?: return null
            var plain = Codec.encode(reply)
            if (plain.size + SEAL_TAG_BYTES > BLE_MAX_MESSAGE_BYTES) {
                log("ble: a ${plain.size}-byte ${reply::class.simpleName} is over the limit; sending too_large")
                plain = Codec.encode(Reply.Error(Reply.Error.TOO_LARGE))
            }
            return session.secure.seal(plain)
        }

        /** Sends one message, whole; false if a fragment could not be sent. */
        private suspend fun sendWhole(message: ByteArray): Boolean {
            val size = port.fragmentSize(device).coerceIn(MIN_FRAGMENT, MAX_FRAGMENT)
            return BleFraming.split(message, size).all { sendFragment(it) }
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

        /** A handshake not finished this long after its Hello is forgotten (and counts as refused). */
        val HANDSHAKE_TIMEOUT = 5.seconds

        /** NotPaired answers and failed handshakes one connection may have; the last one disconnects. */
        const val MAX_REFUSALS = 5

        /** Phones that may be connected without a session at once. */
        const val MAX_WITHOUT_SESSION = 4
    }
}
