package app.backseat.child.server

import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.PlayerHandshake
import app.backseat.protocol.secure.SecureSession
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration

/**
 * The session handshake at the start of every `/v3/control` and `/v3/camera` socket. Until Ready
 * verifies, the socket is sent nothing but Welcome or NotPaired; the caller closes it when [open]
 * gives null. [keyOf] gives a paired remote's key. Safe from any thread.
 *
 * A handshake that is not finished within [timeout] fails, and at most [limit] sockets may be in one
 * at a time: a socket beyond that fails at once, before it is read, so a device that opens sockets
 * and says nothing holds at most [limit] of them, each for [timeout].
 */
internal class SessionDoor(
    private val keyOf: (remoteId: String) -> ByteArray?,
    private val timeout: Duration,
    private val limit: Int,
) {
    private val inHandshake = AtomicInteger()

    /** The socket's session once Ready verifies, or null: the socket must be closed then. */
    suspend fun open(socket: DefaultWebSocketSession, channel: Channel): SealedSocket? {
        if (inHandshake.incrementAndGet() > limit) {
            inHandshake.decrementAndGet()
            return null
        }
        return try {
            withTimeoutOrNull(timeout) { handshake(socket, channel) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // the remote went away mid-handshake
        } finally {
            inHandshake.decrementAndGet()
        }
    }

    private suspend fun handshake(socket: DefaultWebSocketSession, channel: Channel): SealedSocket? {
        val handshake = PlayerHandshake(channel, keyOf)
        val hello = socket.nextBinary() ?: return null
        when (val answer = handshake.receiveHello(hello)) {
            is PlayerHandshake.Answer.Welcome -> socket.send(Frame.Binary(true, answer.message))
            is PlayerHandshake.Answer.NotPaired -> {
                socket.send(Frame.Binary(true, answer.message))
                return null
            }
            PlayerHandshake.Answer.Bad -> return null
        }
        val ready = socket.nextBinary() ?: return null
        val session = handshake.receiveReady(ready) ?: return null
        val remoteId = checkNotNull(handshake.remoteId)
        // Removed while its handshake ran: it gets no session, not even for a moment.
        if (keyOf(remoteId) == null) return null
        return SealedSocket(socket, session, remoteId)
    }

    /** The next frame's bytes; null when the socket ended or the frame is not binary. */
    private suspend fun DefaultWebSocketSession.nextBinary(): ByteArray? {
        val frame = incoming.receiveCatching().getOrNull() ?: return null
        return (frame as? Frame.Binary)?.readBytes()
    }
}

/**
 * A socket past its handshake, for [remoteId]. Several coroutines send on it (the state sender, the
 * request worker, the error replies), so sealing and sending are one step under one lock: the order
 * of the message numbers is the order on the wire. Opening happens only in the socket's one read loop.
 */
internal class SealedSocket(
    private val socket: DefaultWebSocketSession,
    private val session: SecureSession,
    val remoteId: String,
) {
    private val sendLock = Mutex()

    suspend fun send(plain: ByteArray) = sendLock.withLock {
        socket.send(Frame.Binary(true, session.seal(plain)))
    }

    /** The plain text of [frame]; null when it is not binary or does not open, and the socket must close. */
    fun open(frame: Frame): ByteArray? = if (frame is Frame.Binary) session.open(frame.readBytes()) else null
}
