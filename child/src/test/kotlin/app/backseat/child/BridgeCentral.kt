package app.backseat.child

import app.backseat.child.ble.BleEvent
import app.backseat.child.ble.FakeBlePort
import app.backseat.remote.ble.BleCentral
import app.backseat.remote.ble.BleConnection
import app.backseat.remote.ble.BleException
import app.backseat.remote.ble.BleFailure
import app.backseat.remote.ble.BleRadio
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The remote's [BleCentral] over the player's [FakeBlePort], so the remote's real finder and secure link
 * talk to the player's real `BleLink`. One phone, one player, one connection at a time. Kept as honest
 * as a radio:
 * - fragments of [fragment] bytes both ways (the phone's ATT MTU less 3), and never a larger write;
 * - each read, subscription and write takes [OPERATION_MS] (a connection interval) and returns only once
 *   the player has answered it, as the stack does; two at once on a connection fail the test;
 * - what the remote writes before its subscription is answered reaches the player, which drops it (it is
 *   the real link that enforces the order, and the remote that must keep it);
 * - the player's notifications arrive in order; when the player drops the phone, the connection ends,
 *   unless [keepsDroppedConnections] (as Android's GATT server may do): then it stays, and only the
 *   player's error answers tell the remote it was let go;
 * - a write or subscription the player answers with an error fails, as the stack reports it.
 */
class BridgeCentral(private val port: FakeBlePort, private val fragment: Int) : BleCentral {
    /** On unless a test turns it off: then the remote's finder waits, as with Bluetooth off. */
    override val radio: MutableStateFlow<BleRadio> = MutableStateFlow(BleRadio.On)

    /** Every connection made, in order. */
    val connections = mutableListOf<Connection>()
    private val current: Connection? get() = connections.lastOrNull()?.takeUnless { it.ended }

    /** True once two GATT operations ran at once on one connection (which the platforms do not allow). */
    val overlapped: Boolean get() = connections.any { it.overlapped }

    /** Set to have the player's disconnect leave the connection up, as `cancelConnection` is said to do. */
    var keepsDroppedConnections = false

    init {
        port.onNotify = { device, bytes -> if (device == PHONE) current?.notified(bytes) }
        port.onDisconnect = { device -> if (device == PHONE && !keepsDroppedConnections) current?.dropped() }
    }

    override fun start() = Unit

    override fun scan(): Flow<String> = flow {
        emit(PLAYER)
        awaitCancellation()
    }

    override suspend fun connect(peripheral: String): BleConnection {
        check(peripheral == PLAYER) { "no such player: $peripheral" }
        check(current == null) { "a second connection while one is open" }
        delay(OPERATION_MS)
        port.sizes[PHONE] = fragment
        val connection = Connection()
        connections += connection
        port.emit(BleEvent.Connected(PHONE))
        return connection
    }

    inner class Connection : BleConnection {
        override val peripheral: String = PLAYER
        override val maxFragment: Int = fragment
        private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        override val notifications: ReceiveChannel<ByteArray> = incoming

        var ended = false
            private set
        var overlapped = false
            private set
        private var busy = false

        override suspend fun readInfo(): ByteArray = op { port.info.copyOf() }

        override suspend fun subscribe() = op { answered(port.subscribe(PHONE)) }

        override suspend fun write(fragment: ByteArray) = op {
            if (fragment.size > maxFragment) throw AssertionError("a ${fragment.size}-byte write over $maxFragment")
            answered(port.writeFragment(PHONE, fragment.copyOf()))
        }

        override fun disconnect() {
            if (ended) return
            end()
            port.emit(BleEvent.Disconnected(PHONE))
        }

        fun notified(bytes: ByteArray) {
            incoming.trySend(bytes.copyOf())
        }

        /** The player's link dropped this phone; the stack reports it back, as it does. */
        fun dropped() {
            end()
            port.emit(BleEvent.Disconnected(PHONE))
        }

        private fun end() {
            ended = true
            incoming.close()
        }

        private suspend fun <T> op(block: suspend () -> T): T {
            if (busy) {
                overlapped = true
                throw AssertionError("two GATT operations at once on one connection")
            }
            if (ended) throw BleException(BleFailure.Failed, "not connected")
            busy = true
            try {
                delay(OPERATION_MS)
                if (ended) throw BleException(BleFailure.Failed, "disconnected")
                return block()
            } finally {
                busy = false
            }
        }

        /** Waits for the player's answer to request [id]: the result of a write comes only with it. */
        private suspend fun answered(id: Int) {
            val ok = withTimeoutOrNull(ANSWER_TIMEOUT_MS) {
                while (true) {
                    port.answerTo(id)?.let { return@withTimeoutOrNull it }
                    if (ended) throw BleException(BleFailure.Failed, "disconnected")
                    delay(1)
                }
                @Suppress("UNREACHABLE_CODE")
                false
            } ?: throw BleException(BleFailure.Failed, "no answer")
            if (!ok) throw BleException(BleFailure.Failed, "write not permitted")
        }
    }

    companion object {
        const val PLAYER = "the-player"
        const val PHONE = "AA:BB:CC:DD:EE:01"
        const val OPERATION_MS = 10L
        const val ANSWER_TIMEOUT_MS = 30_000L
    }
}
