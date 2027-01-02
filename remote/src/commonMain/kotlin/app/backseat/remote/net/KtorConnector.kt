package app.backseat.remote.net

import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.protocol.Codec
import app.backseat.protocol.DEFAULT_PORT
import app.backseat.protocol.FILE_MAX_MESSAGE_BYTES
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.Paths
import app.backseat.protocol.PingInfo
import app.backseat.protocol.SoundFormat
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.SecureSession
import app.backseat.protocol.secure.SEAL_TAG_BYTES
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * Plain `http://` and `ws://` on [DEFAULT_PORT]; the platform supplies the [engine]. Every socket is a
 * [MessagePipe] of binary frames: the pairing exchange on `/v3/pair`, and the session handshake, then
 * sealed messages, on `/v3/control`, `/v3/camera`, `/v3/audio` and `/v3/files`.
 */
class KtorConnector(
    private val engine: HttpClientEngine,
    private val port: Int = DEFAULT_PORT, // only tests use another port
) : Connector {

    private val ownScope = CoroutineScope(SupervisorJob())

    /**
     * `/v3/ping`, `/v3/pair` and `/v3/control`. Anyone on the network can answer before the handshake,
     * so a message has a limit, set before any is read; it is far above the largest library a player
     * sends (the video list is a few hundred bytes a video, the biggest message on this socket).
     */
    private val client = HttpClient(engine) {
        install(WebSockets) { maxFrameSize = MAX_CONTROL_FRAME_BYTES }
        install(HttpTimeout)
        expectSuccess = false
    }

    /** `/v3/camera` only: the same engine, with the camera's limit: one sealed JPEG. */
    private val cameraClient = HttpClient(engine) {
        install(WebSockets) { maxFrameSize = (CAMERA_MAX_FRAME_BYTES + SEAL_TAG_BYTES).toLong() }
        install(HttpTimeout)
        expectSuccess = false
    }

    /** `/v3/audio` only: likewise, with one sealed piece of sound as the limit. */
    private val audioClient = HttpClient(engine) {
        install(WebSockets) { maxFrameSize = (SoundFormat.MAX_CHUNK_BYTES + SEAL_TAG_BYTES).toLong() }
        install(HttpTimeout)
        expectSuccess = false
    }

    /** `/v3/files` only: likewise, with one listing or one piece of a video. */
    private val filesClient = HttpClient(engine) {
        install(WebSockets) { maxFrameSize = (FILE_MAX_MESSAGE_BYTES + SEAL_TAG_BYTES).toLong() }
        install(HttpTimeout)
        expectSuccess = false
    }

    override suspend fun ping(host: String, timeoutMs: Long): PingInfo? = try {
        withTimeoutOrNull(timeoutMs) {
            val response = client.get(http(host, Paths.PING)) {
                timeout {
                    connectTimeoutMillis = timeoutMs
                    requestTimeoutMillis = timeoutMs
                }
            }
            if (response.status != HttpStatusCode.OK) return@withTimeoutOrNull null
            // A player of this version names itself with a real id; another version is passed on as it is,
            // so the parent can be told to update.
            Codec.decodePing(response.bodyAsText())?.takeIf { it.protocol != PROTOCOL_VERSION || PairingWire.isId(it.player) }
        }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    override suspend fun pair(host: String, code: String, name: String, keep: (Pairing) -> Unit): PairOutcome {
        require(PairingWire.isCode(code)) { "a code is six digits" }
        val pipe = try {
            pipe(client, host, Paths.PAIR)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return PairOutcome.Failed
        }
        // The pairing the exchange made, handed to [keep] only once the player has closed the socket (it
        // does so after it has stored this remote), or the wait for that is over: a pairing kept at once
        // would wake the caller's connect, whose Hello could reach the player before it holds the remote,
        // and be refused. Also handed over when the caller is cancelled after the exchange made it, while
        // the closing message goes out or during the wait: the player may hold the remote by then.
        var made: Pairing? = null
        var handed = false
        fun handOver() {
            val pairing = made ?: return // the exchange made none: nothing to keep
            if (handed) return
            handed = true
            keep(pairing)
        }
        try {
            val outcome = pipe.pair(code, name) { made = it }
            // The player keeps this remote only once it has the closing message, and then closes the
            // socket itself: hanging up first could lose that message on the way.
            if (outcome is PairOutcome.Paired) {
                withTimeoutOrNull(PAIRED_CLOSE_WAIT_MS) { while (pipe.incoming.receiveCatching().isSuccess) continue }
                handOver()
            }
            return outcome
        } catch (e: CancellationException) {
            handOver()
            throw e
        } finally {
            pipe.close()
        }
    }

    override suspend fun open(host: String, pairing: Pairing): Link {
        val pipe = pipe(client, host, Paths.CONTROL)
        val session = try {
            pipe.handshake(pairing, Channel.Control)
        } catch (e: Throwable) {
            pipe.close()
            throw e
        }
        return SecureLink(pipe, session)
    }

    /**
     * `/v3/camera`: after the handshake, each message opened is one JPEG, emitted as it came. Completes
     * when the socket closes, also when a message is larger than one sealed [CAMERA_MAX_FRAME_BYTES]
     * (the player never sends one), so memory stays bounded, and when a message does not open. Nothing
     * is sent after Ready. Cancelling the collector closes the socket.
     */
    override fun camera(host: String, pairing: Pairing): Flow<ByteArray> = messages(cameraClient, host, Paths.CAMERA, pairing, Channel.Camera)

    /** As [camera], with a limit of one sealed [SoundFormat.MAX_CHUNK_BYTES]. */
    override fun audio(host: String, pairing: Pairing): Flow<ByteArray> = messages(audioClient, host, Paths.AUDIO, pairing, Channel.Audio)

    override suspend fun files(host: String, pairing: Pairing): FileLink = sealed(Paths.FILES, host, pairing, Channel.Files, ::SealedFileLink)

    // The same limit: a NAS may hold very many shows.
    override suspend fun nas(host: String, pairing: Pairing): NasLink = sealed(Paths.NAS, host, pairing, Channel.Nas, ::SealedNasLink)

    private suspend fun <T> sealed(path: String, host: String, pairing: Pairing, channel: Channel, link: (MessagePipe, SecureSession) -> T): T {
        val pipe = pipe(filesClient, host, path)
        val session = try {
            pipe.handshake(pairing, channel)
        } catch (e: Throwable) {
            pipe.close()
            throw e
        }
        return link(pipe, session)
    }

    private fun messages(client: HttpClient, host: String, path: String, pairing: Pairing, channel: Channel): Flow<ByteArray> = flow {
        val pipe = pipe(client, host, path)
        try {
            val session = pipe.handshake(pairing, channel)
            while (true) {
                val sealed = pipe.incoming.receiveCatching().getOrNull() ?: break
                // One that does not open: something other than the player is talking, or one was lost.
                emit(session.open(sealed) ?: break)
            }
        } finally {
            pipe.close()
        }
    }

    private suspend fun pipe(client: HttpClient, host: String, path: String): MessagePipe =
        WebSocketPipe(session(client, host, path), ownScope)

    /**
     * Ktor finishes the upgrade on the client's own scope, so cancelling the caller does not stop
     * it. A session that completes after the caller gave up is closed here instead of being left
     * open, answering the player's pings.
     */
    private suspend fun session(client: HttpClient, host: String, path: String): DefaultClientWebSocketSession {
        val pending = ownScope.async {
            client.webSocketSession(ws(host, path)) {
                timeout { connectTimeoutMillis = OPEN_TIMEOUT_MS }
            }
        }
        try {
            return pending.await()
        } catch (e: Throwable) {
            pending.invokeOnCompletion { failure ->
                if (failure == null) {
                    @OptIn(ExperimentalCoroutinesApi::class)
                    pending.getCompleted().cancel()
                }
            }
            throw e
        }
    }

    /** Releases the engine; the connector cannot be used afterwards. */
    fun close() {
        ownScope.cancel()
        client.close()
        cameraClient.close()
        audioClient.close()
        filesClient.close()
        engine.close() // the clients leave an engine they were given open
    }

    private fun http(host: String, path: String) = "http://${authority(host, port)}$path"
    private fun ws(host: String, path: String) = "ws://${authority(host, port)}$path"

    private companion object {
        const val OPEN_TIMEOUT_MS = 3_000L

        /** How long a paired remote waits for the player to close the pairing socket. */
        const val PAIRED_CLOSE_WAIT_MS = 2_000L

        const val MAX_CONTROL_FRAME_BYTES = 16L * 1024 * 1024
    }
}

/** `host:port`; IPv6 literals get brackets and a `%zone` becomes `%25zone`. */
internal fun authority(host: String, port: Int = DEFAULT_PORT): String {
    val bare = host.removePrefix("[").removeSuffix("]")
    if (':' !in bare) return "$bare:$port"
    return "[${bare.replace("%25", "%").replace("%", "%25")}]:$port"
}

/**
 * A WebSocket's binary frames as a [MessagePipe]: one frame, one message. Nothing of this protocol is
 * text, so a text frame ends the pipe. [close] says goodbye with a close frame in the background on
 * [closer], for at most [CLOSE_TIMEOUT_MS], and then drops the connection.
 */
private class WebSocketPipe(
    private val session: DefaultClientWebSocketSession,
    private val closer: CoroutineScope,
) : MessagePipe {

    // Taken by the first close and never given back; tryLock is the atomic test-and-set.
    private val closing = Mutex()
    @Volatile private var ended = false

    // A child of the session: it ends when the session does, for whatever reason, and so does incoming.
    @OptIn(ExperimentalCoroutinesApi::class)
    override val incoming: ReceiveChannel<ByteArray> = session.produce {
        while (true) {
            val frame = session.incoming.receiveCatching().getOrNull() ?: break
            if (frame !is Frame.Binary) break
            send(frame.readBytes())
        }
        // The connection ended, or the peer sent what this protocol never does: either way it is over.
        // Only end(): this may run before the constructor has assigned [incoming], which ends with it anyway.
        end()
    }

    override suspend fun send(message: ByteArray): Boolean {
        if (ended) return false
        return try {
            session.outgoing.send(Frame.Binary(true, message))
            true
        } catch (e: Exception) {
            // A closed or cancelled socket; the caller's own cancellation goes on from here.
            currentCoroutineContext().ensureActive()
            close()
            false
        }
    }

    override fun close() {
        incoming.cancel() // does nothing once it is closed
        end()
    }

    /** Marks the pipe ended and says goodbye, once; never touches [incoming]. */
    private fun end() {
        if (!closing.tryLock()) return
        ended = true
        // The connector was closed: no goodbye, the connection goes at once.
        if (!closer.isActive) return session.cancel()
        closer.launch {
            withTimeoutOrNull(CLOSE_TIMEOUT_MS) {
                try {
                    session.close(CloseReason(CloseReason.Codes.NORMAL, ""))
                } catch (e: Exception) {
                    // Closing already (the player closed first): Ktor's own answer is on its way.
                }
                session.coroutineContext.job.join() // the close frame has to go out before the socket is dropped
            }
            session.cancel()
        }
    }

    private companion object {
        const val CLOSE_TIMEOUT_MS = 500L
    }
}
