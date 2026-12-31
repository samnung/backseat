package app.backseat.remote.ble

import app.backseat.protocol.BleFraming
import app.backseat.remote.net.MessagePipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * A Bluetooth connection to the player as a [MessagePipe]: whole messages either way, cut into
 * fragments by [BleFraming] and put together again. The pairing exchange, the handshake and the
 * session run on it as on a WebSocket. The connection must be subscribed before the first [send]: the
 * player drops what comes before that.
 *
 * A message goes out whole, one fragment after the other, each written with response, one message at a
 * time. A fragment that cannot be written (an error, or no answer within [writeTimeoutMs]) ends the
 * connection rather than leave a message half sent: the framing cannot give up on a message part-way
 * (see `BleFraming.Assembler`). So does a [send] cancelled part-way.
 *
 * [activity] ticks on every fragment that arrives: a large reply (the library) takes many seconds and
 * holds back the player's states meanwhile, so liveness is judged by fragments, not by messages.
 */
class BlePipe(private val connection: BleConnection, private val writeTimeoutMs: Long = WRITE_TIMEOUT_MS) : MessagePipe {
    private val received = Channel<ByteArray>(MAX_UNREAD)
    private val sending = Mutex()

    @Volatile private var closed = false

    private val _activity = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** One item per fragment received (conflated). */
    val activity: Flow<Unit> = _activity.asSharedFlow()

    /**
     * Holds at most [MAX_UNREAD] messages nobody has read yet. One more ends the connection: dropping one
     * would put the two sides out of step (every message of a session is numbered), and a reader that far
     * behind, or none at all, means nobody is using the link.
     */
    override val incoming: ReceiveChannel<ByteArray> get() = received

    // Puts the notifications together as they arrive, on whatever thread delivers them, so the pipe needs
    // no scope of its caller's. It ends when the connection does (notifications close) or on close().
    private val reader = CoroutineScope(Dispatchers.Unconfined).launch {
        val assembler = BleFraming.Assembler()
        try {
            for (fragment in connection.notifications) {
                _activity.tryEmit(Unit)
                val message = assembler.accept(fragment) ?: continue
                if (received.trySend(message).isFailure) {
                    close()
                    break
                }
            }
        } finally {
            received.close()
        }
    }

    override suspend fun send(message: ByteArray): Boolean = sending.withLock {
        if (closed) return@withLock false
        val size = connection.maxFragment.coerceIn(MIN_FRAGMENT, MAX_FRAGMENT)
        for (fragment in BleFraming.split(message, size)) {
            val written = try {
                withTimeoutOrNull(writeTimeoutMs) { connection.write(fragment) } != null
            } catch (e: CancellationException) {
                // Cancelled part-way: the rest of this message will never follow, so neither may another.
                close()
                throw e
            } catch (e: BleException) {
                false
            }
            if (!written || closed) {
                close()
                return@withLock false
            }
        }
        true
    }

    /** Ends the connection; [incoming] closes. Calling it again does nothing. */
    override fun close() {
        if (closed) return
        closed = true
        reader.cancel()
        received.close()
        connection.disconnect()
    }

    internal companion object {
        const val WRITE_TIMEOUT_MS = 5_000L

        /** Whole messages that may wait unread; one more ends the connection (see [incoming]). */
        const val MAX_UNREAD = 64
        const val MIN_FRAGMENT = 20
        const val MAX_FRAGMENT = 512
    }
}
