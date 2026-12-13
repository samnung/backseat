package app.backseat.remote.net

import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.protocol.Codec
import app.backseat.protocol.Command
import app.backseat.protocol.DEFAULT_PORT
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.Reply
import app.backseat.protocol.ServerMessage
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Plain `http://` and `ws://` on [DEFAULT_PORT]; the platform supplies the [engine]. */
class KtorConnector(
    engine: HttpClientEngine,
    private val port: Int = DEFAULT_PORT, // only tests use another port
) : Connector {

    private val ownScope = CoroutineScope(SupervisorJob())

    private val client = HttpClient(engine) {
        install(WebSockets)
        install(HttpTimeout)
        expectSuccess = false
    }

    /** `/camera` only: the same engine, with a message limit set before any message is read. */
    private val cameraClient = HttpClient(engine) {
        install(WebSockets) { maxFrameSize = CAMERA_MAX_FRAME_BYTES.toLong() }
        install(HttpTimeout)
        expectSuccess = false
    }

    override suspend fun ping(host: String, timeoutMs: Long): Boolean = try {
        withTimeoutOrNull(timeoutMs) {
            val response = client.get(http(host, "/ping")) {
                timeout {
                    connectTimeoutMillis = timeoutMs
                    requestTimeoutMillis = timeoutMs
                }
            }
            response.status == HttpStatusCode.OK && response.bodyAsText().trimEnd() == PING_BODY
        } ?: false
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        false
    }

    override suspend fun open(host: String): Link = KtorLink(session(client, host, "/control"))

    /**
     * `/camera`: each binary message is one JPEG, emitted as it came; anything else is ignored. Throws
     * when the socket cannot be opened. Completes when the socket closes, also when a message is larger
     * than [CAMERA_MAX_FRAME_BYTES] (the Android never sends one), so memory stays bounded. Cancelling the
     * collector closes the socket.
     */
    override fun camera(host: String): Flow<ByteArray> = flow {
        val session = session(cameraClient, host, "/camera")
        try {
            // A close, with or without an error, ends the loop; only cancellation throws.
            while (true) {
                val frame = session.incoming.receiveCatching().getOrNull() ?: break
                if (frame is Frame.Binary) emit(frame.data)
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    withTimeoutOrNull<Unit>(CLOSE_TIMEOUT_MS) {
                        session.close(CloseReason(CloseReason.Codes.NORMAL, ""))
                        session.coroutineContext.job.join()
                    }
                } catch (e: Exception) {
                    // already closed: nothing to say goodbye to
                }
                session.cancel()
            }
        }
    }

    /**
     * Ktor finishes the handshake on the client's own scope, so cancelling the caller does not stop
     * it. A session that completes after the caller gave up is closed here instead of being left
     * open, answering the Android's pings.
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
    }

    override suspend fun library(host: String): LibraryResponse? = fetch(host, "/library") { response ->
        Codec.decodeLibrary(response.bodyAsText())
    }

    override suspend fun thumb(host: String, videoId: String): ByteArray? =
        fetch(host, "/thumb/${videoId.encodeURLPathPart()}") { it.bodyAsBytes() }

    private suspend fun <T : Any> fetch(
        host: String,
        path: String,
        read: suspend (io.ktor.client.statement.HttpResponse) -> T?,
    ): T? = try {
        withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            val response = client.get(http(host, path)) {
                timeout {
                    connectTimeoutMillis = FETCH_TIMEOUT_MS
                    requestTimeoutMillis = FETCH_TIMEOUT_MS
                }
            }
            if (response.status == HttpStatusCode.OK) read(response) else null
        }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    private fun http(host: String, path: String) = "http://${authority(host, port)}$path"
    private fun ws(host: String, path: String) = "ws://${authority(host, port)}$path"

    private companion object {
        const val PING_BODY = "backseat ok"
        const val OPEN_TIMEOUT_MS = 3_000L
        const val FETCH_TIMEOUT_MS = 5_000L
        const val CLOSE_TIMEOUT_MS = 500L
    }
}

/** `host:port`; IPv6 literals get brackets and a `%zone` becomes `%25zone`. */
internal fun authority(host: String, port: Int = DEFAULT_PORT): String {
    val bare = host.removePrefix("[").removeSuffix("]")
    if (':' !in bare) return "$bare:$port"
    return "[${bare.replace("%25", "%").replace("%", "%25")}]:$port"
}

private class KtorLink(private val session: DefaultClientWebSocketSession) : Link {

    override val messages: Flow<Reply> = flow {
        try {
            // A close, with or without an error, ends the loop; only cancellation throws.
            while (true) {
                val frame = session.incoming.receiveCatching().getOrNull() ?: break
                if (frame is Frame.Text) Codec.decodeServerMessage(frame.readText())?.let { emit(it.toReply()) }
            }
        } finally {
            withContext(NonCancellable) {
                withTimeoutOrNull<Unit>(CLOSE_TIMEOUT_MS) {
                    session.close(CloseReason(CloseReason.Codes.NORMAL, ""))
                    session.coroutineContext.job.join() // the close frame has to go out before the socket is dropped
                }
                session.cancel()
            }
        }
    }

    override suspend fun send(command: Command) {
        try {
            session.send(Frame.Text(Codec.encode(command)))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
        }
    }

    // Version 2 fetches these over HTTP, through the connector.
    override suspend fun library(): LibraryResponse? = null

    override suspend fun thumb(videoId: String): ByteArray? = null

    private fun ServerMessage.toReply(): Reply = when (this) {
        is ServerMessage.State -> Reply.State(state)
        is ServerMessage.Error -> Reply.Error(code)
    }

    private companion object {
        const val CLOSE_TIMEOUT_MS = 500L
    }
}
