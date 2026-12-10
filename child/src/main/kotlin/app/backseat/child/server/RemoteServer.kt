package app.backseat.child.server

import app.backseat.child.camera.CameraFeed
import app.backseat.child.camera.CameraWatchers
import app.backseat.child.core.CarController
import app.backseat.child.core.Source
import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.protocol.Codec
import app.backseat.protocol.DEFAULT_PORT
import app.backseat.protocol.PlayerState
import app.backseat.protocol.ServerMessage
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The HTTP and WebSocket side of the child: remotes read the state and the library, and send commands.
 * It only ever calls [CarController.handle] and read-only accessors, so nothing a remote does can stop
 * the player. No android.* here, so it runs in plain JVM tests.
 *
 * Every `/control` socket has its own coroutine that sends the newest state; a socket that does not
 * read only delays itself. Every `/camera` socket likewise sends the newest JPEG of [camera], one binary
 * message each, and counts as a watcher in [watchers] for as long as it is open.
 *
 * Only peers on the phone's own network get an answer ([PeerRule]); any other gets 403 on every route,
 * so no socket opens. Each refused address is logged once.
 */
class RemoteServer(
    private val controller: CarController,
    private val camera: CameraFeed,
    private val watchers: CameraWatchers,
    private val thumb: suspend (videoId: String) -> ByteArray?,
    /** A remote that answers no ping for [pingTimeout] is dropped. Tests shorten both. */
    private val pingPeriod: Duration = 5.seconds,
    private val pingTimeout: Duration = 10.seconds,
    /**
     * A `/control` socket that has been sent nothing for this long gets the current state again.
     * The remote cannot see engine-level pings, so without this a dead Android and a quiet one look
     * the same to it. Tests shorten it.
     */
    private val heartbeat: Duration = 2.seconds,
    /** Whether the socket's peer address may be answered; tests replace it. */
    private val peerAllowed: (String) -> Boolean = { PeerRule.allows(it) },
    private val log: (String) -> Unit = {},
) {
    private var engine: EmbeddedServer<*, *>? = null
    private val sockets = AtomicInteger()

    /** Refused peer addresses already logged; bounded, so a flood cannot grow it. */
    private val refusedLogged: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** `/control` sockets whose handler, sender included, has not finished yet. */
    val controlSockets: Int get() = sockets.get()

    /** Installs everything; tests call it directly, [start] calls it for the real server. */
    fun Application.routes() {
        install(WebSockets) {
            pingPeriod = this@RemoteServer.pingPeriod
            timeout = pingTimeout
            maxFrameSize = MAX_INCOMING_FRAME_BYTES
        }
        // Before routing: a refused peer reaches no route, and a WebSocket upgrade is refused with the rest.
        intercept(ApplicationCallPipeline.Plugins) {
            val peer = call.request.local.remoteAddress
            if (!isAllowed(peer)) {
                call.respond(HttpStatusCode.Forbidden)
                finish()
            }
        }
        routing {
            ping()
            library()
            thumbnail()
            control()
            camera()
        }
    }

    /** Listens on [port] for IPv4 and IPv6. Throws if the port cannot be bound; nothing is left running then. */
    @Synchronized
    fun start(port: Int = DEFAULT_PORT) {
        check(engine == null) { "already started" }
        // "::" is dual-stack on Android: IPv6 and IPv4 clients on the same port.
        val created = embeddedServer(CIO, host = "::", port = port) { routes() }
        try {
            created.start(wait = false)
        } catch (e: Throwable) {
            try {
                created.stop(0, 0)
            } catch (_: Exception) {
                // keep the bind failure as the error
            }
            throw e
        }
        engine = created
    }

    @Synchronized
    fun stop() {
        engine?.stop(GRACE_MS, TIMEOUT_MS)
        engine = null
    }

    private fun isAllowed(peer: String): Boolean {
        val allowed = try {
            peerAllowed(peer)
        } catch (e: Exception) {
            false
        }
        if (!allowed && refusedLogged.size < MAX_REFUSED_LOGGED && refusedLogged.add(peer)) {
            log("server: refused $peer, not on this phone's network")
        }
        return allowed
    }

    private fun Route.ping() {
        get("/ping") { call.respondText("backseat ok") }
    }

    private fun Route.library() {
        get("/library") {
            call.respondText(Codec.encode(controller.library()), ContentType.Application.Json)
        }
    }

    private fun Route.thumbnail() {
        get("/thumb/{videoId}") {
            val id = call.parameters["videoId"]
            if (id.isNullOrEmpty() || '/' in id || '\\' in id || ".." in id) {
                return@get call.respond(HttpStatusCode.NotFound)
            }
            val bytes = try {
                thumb(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (bytes == null) call.respond(HttpStatusCode.NotFound) else call.respondBytes(bytes, ContentType.Image.JPEG)
        }
    }

    private fun Route.control() {
        webSocket("/control") {
            sockets.incrementAndGet()
            // Completes only when the handler and every coroutine it started have ended.
            coroutineContext.job.invokeOnCompletion { sockets.decrementAndGet() }
            val lastSent = LastSent()
            val sender = launch { sendStates(lastSent) }
            controller.onRemoteConnected()
            try {
                for (frame in incoming) {
                    if (frame is Frame.Text) onText(frame.readText(), lastSent)
                    // Binary and anything else: ignored.
                }
            } finally {
                sender.cancel() // or the handler would wait for it, and a reconnecting remote would leak one
            }
        }
    }

    /**
     * The camera picture: each frame as one binary message. The socket watches from the handshake until
     * its handler ends, however it ends (a close frame, a dropped connection, a missed ping), so
     * [CameraWatchers.joined] and [CameraWatchers.left] come exactly once each. Nothing the remote
     * sends matters.
     */
    private fun Route.camera() {
        webSocket("/camera") {
            watchers.joined()
            try {
                val sender = launch { sendFrames() }
                try {
                    // Read only to notice the end; what the remote sends is dropped.
                    while (incoming.receiveCatching().isSuccess) continue
                } finally {
                    sender.cancel()
                }
            } finally {
                watchers.left()
            }
        }
    }

    /**
     * Holds only the newest frame for this socket: a slow remote skips frames, and never makes this
     * or any other socket queue them. A frame over [CAMERA_MAX_FRAME_BYTES] is dropped, not split (the
     * remote would close the socket on it), and the first one is logged. A failed send ends this socket only.
     */
    private suspend fun DefaultWebSocketServerSession.sendFrames() {
        val newest = Channel<ByteArray>(Channel.CONFLATED)
        val listener = launch { camera.frames.collect { newest.trySend(it) } }
        var oversizeLogged = false
        try {
            for (jpeg in newest) {
                if (jpeg.size > CAMERA_MAX_FRAME_BYTES) {
                    if (!oversizeLogged) {
                        oversizeLogged = true
                        log("camera: dropped a ${jpeg.size}-byte frame, over the $CAMERA_MAX_FRAME_BYTES-byte limit")
                    }
                    continue
                }
                send(Frame.Binary(true, jpeg))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            try {
                close() // the remote is gone; nothing to report
            } catch (_: Exception) {
            }
        } finally {
            listener.cancel()
        }
    }

    /** When a socket was last sent anything; the state sender and the error replies both write it. */
    private class LastSent {
        @Volatile private var at = TimeSource.Monotonic.markNow()
        fun mark() { at = TimeSource.Monotonic.markNow() }
        fun idle(): Duration = at.elapsedNow()
    }

    /**
     * The current state, then every later one; a slow socket skips states in between. When nothing
     * has been sent for [heartbeat], the current state goes out again. This is the only state writer
     * of the socket. A failed send ends this socket only.
     */
    private suspend fun DefaultWebSocketServerSession.sendStates(lastSent: LastSent) {
        try {
            var sent: PlayerState? = null
            while (true) {
                val wait = (heartbeat - lastSent.idle()).coerceAtLeast(Duration.ZERO)
                val next = withTimeoutOrNull(wait) { controller.state.first { it != sent } } ?: controller.state.value
                send(Frame.Text(Codec.encode(ServerMessage.State(next))))
                lastSent.mark()
                sent = next
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            try {
                close() // the remote is gone; nothing to report
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun DefaultWebSocketServerSession.onText(text: String, lastSent: LastSent) {
        val command = Codec.decodeCommand(text)
        if (command == null) {
            try {
                send(Frame.Text(Codec.encode(ServerMessage.Error("bad_message"))))
                lastSent.mark()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The remote went away between its frame and our answer.
            }
        } else {
            controller.handle(command, Source.Remote)
        }
    }

    private companion object {
        /** What a remote may send in one message (its commands are a few hundred bytes); not the camera limit. */
        const val MAX_INCOMING_FRAME_BYTES = 64L * 1024
        const val MAX_REFUSED_LOGGED = 256
        const val GRACE_MS = 100L
        const val TIMEOUT_MS = 500L
    }
}
