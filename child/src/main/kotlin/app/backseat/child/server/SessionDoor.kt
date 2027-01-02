package app.backseat.child.server

import app.backseat.child.pairing.PairedRemote
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.PlayerHandshake
import app.backseat.protocol.secure.SecureSession
import app.backseat.protocol.secure.constantTimeEquals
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
 * The session handshake at the start of every `/v3/control`, `/v3/camera` and `/v3/audio` socket. Until Ready
 * verifies, the socket is sent nothing but Welcome or NotPaired; the caller closes it when [open]
 * gives null. The keys come from [registry]. Safe from any thread.
 *
 * A handshake that is not finished within [timeout] fails, and at most [limit] sockets may be in one
 * at a time: a socket beyond that fails at once, before it is read, so a device that opens sockets
 * and says nothing holds at most [limit] of them, each for [timeout].
 */
internal class SessionDoor(
    private val registry: RemoteRegistry,
    private val timeout: Duration,
    private val limit: Int,
    private val log: (String) -> Unit,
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
            // Mostly the remote went away; anything else is worth a line, with its kind only.
            if (!e.isConnectionEnd()) log("server: a handshake ended on ${e::class.java.name}")
            null
        } finally {
            inHandshake.decrementAndGet()
        }
    }

    private suspend fun handshake(socket: DefaultWebSocketSession, channel: Channel): SealedSocket? {
        // The key the session is made from, kept to notice when the registry no longer holds it.
        var key: ByteArray? = null
        val handshake = PlayerHandshake(channel, { id -> registry.keyOf(id).also { key = it } })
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
        val sealed = SealedSocket(
            write = { socket.send(Frame.Binary(true, it)) },
            session = session,
            remoteId = checkNotNull(handshake.remoteId),
            key = checkNotNull(key),
        )
        // Removed, or paired again with a new key, while its handshake ran: no session, not even for a moment.
        return sealed.takeIf { it.isPairedIn(registry.remotes.value) }
    }

    /** The next frame's bytes; null when the socket ended or the frame is not binary. */
    private suspend fun DefaultWebSocketSession.nextBinary(): ByteArray? {
        val frame = incoming.receiveCatching().getOrNull() ?: return null
        return (frame as? Frame.Binary)?.readBytes()
    }
}

/**
 * A socket past its handshake, for [remoteId], whose session was made from [key]. Several coroutines
 * send on it (the state sender, the request worker, the error replies), so sealing and handing the
 * message to [write] are one step under one lock: the order of the message numbers is the order on the
 * wire. Opening happens only in the socket's one read loop.
 */
internal class SealedSocket(
    private val write: suspend (sealed: ByteArray) -> Unit,
    private val session: SecureSession,
    val remoteId: String,
    private val key: ByteArray,
) {
    private val sendLock = Mutex()

    suspend fun send(plain: ByteArray) = sendLock.withLock { write(session.seal(plain)) }

    /** The plain text of [frame]; null when it is not binary or does not open, and the socket must close. */
    fun open(frame: Frame): ByteArray? = if (frame is Frame.Binary) session.open(frame.readBytes()) else null

    /** True while [remotes] holds this remote with the key its session was made from. */
    fun isPairedIn(remotes: List<PairedRemote>): Boolean =
        remotes.any { it.id == remoteId && constantTimeEquals(it.key, key) }
}
