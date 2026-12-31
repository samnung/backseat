package app.backseat.child.server

import app.backseat.child.camera.CameraFeed
import app.backseat.child.camera.CameraWatchers
import app.backseat.child.core.CarController
import app.backseat.child.core.Source
import app.backseat.child.library.NoVideoFiles
import app.backseat.child.library.OpenVideo
import app.backseat.child.library.VideoFiles
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.child.sound.NoSound
import app.backseat.child.sound.SoundFeed
import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.protocol.Codec
import app.backseat.protocol.DEFAULT_PORT
import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.FileCodec
import app.backseat.protocol.FileReply
import app.backseat.protocol.FileRequest
import app.backseat.protocol.Paths
import app.backseat.protocol.PingInfo
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.SystemCrypto
import app.backseat.protocol.thumbReply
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
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import app.backseat.protocol.secure.Channel as SessionChannel

/**
 * The HTTP and WebSocket side of the child: remotes read the state and the library, send commands and
 * watch the camera, but only remotes paired with a code (the [registry]). It only ever calls
 * [CarController.handle] and read-only accessors, so nothing a remote does can stop the player. No
 * android.* here, so it runs in plain JVM tests.
 *
 * `/v3/ping` answers anyone: the player's id, and whether pairing mode is open. `/v3/pair` carries one
 * pairing exchange of the [desk]. `/v3/control`, `/v3/camera`, `/v3/audio` and `/v3/files` start with the session handshake
 * ([SessionDoor]): until Ready verifies, a socket is sent nothing but Welcome or NotPaired, and after
 * it every message is sealed. A message that does not open ends the socket unanswered, and a socket
 * whose remote leaves the [registry], or is paired again with a new key, is closed at once.
 *
 * Every `/v3/control` socket has its own coroutine that sends the newest state, and its own worker that
 * answers library and thumbnail requests in turn; a socket that does not read only delays itself.
 * Every `/v3/camera` socket likewise sends the newest JPEG of [camera], one sealed message each, and
 * counts as a watcher in [watchers] from its handshake until it ends. Every `/v3/audio` socket sends
 * the pieces of [sound] in order, one sealed message each, and listens for just as long.
 *
 * Only peers on the phone's own network get an answer ([PeerRule]); any other gets 403 on every path,
 * so no socket opens. Each refused address is logged once.
 */
class RemoteServer(
    private val controller: CarController,
    private val camera: CameraFeed,
    private val watchers: CameraWatchers,
    private val thumb: suspend (videoId: String) -> ByteArray?,
    private val registry: RemoteRegistry,
    private val desk: PairingDesk,
    /** A remote that answers no ping for [pingTimeout] is dropped. Tests shorten both. */
    private val pingPeriod: Duration = 5.seconds,
    private val pingTimeout: Duration = 10.seconds,
    /**
     * A `/v3/control` socket that has been sent nothing for this long gets the current state again.
     * The remote cannot see engine-level pings, so without this a dead Android and a quiet one look
     * the same to it. Tests shorten it.
     */
    private val heartbeat: Duration = 2.seconds,
    /** A session handshake not finished in this time closes its socket. */
    handshakeTimeout: Duration = 5.seconds,
    /** Sockets that may be in a session handshake at once; one more is closed at once. */
    maxHandshakes: Int = 8,
    /** Whether the socket's peer address may be answered; tests replace it. */
    private val peerAllowed: (String) -> Boolean = { PeerRule.allows(it) },
    private val log: (String) -> Unit = {},
    private val sound: SoundFeed = NoSound,
    private val files: VideoFiles = NoVideoFiles,
) {
    private var engine: EmbeddedServer<*, *>? = null
    private val sockets = AtomicInteger()
    private val door = SessionDoor(registry, handshakeTimeout, maxHandshakes)

    /** Refused peer addresses already logged; bounded, so a flood cannot grow it. */
    private val refusedLogged: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** `/v3/control` sockets whose handler, its coroutines included, has not finished yet. */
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
        // The paths of earlier versions are not here: an old remote gets 404.
        routing {
            ping()
            pair()
            control()
            camera()
            audio()
            files()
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
        get(Paths.PING) {
            val info = PingInfo(player = registry.playerId, pairing = desk.mode.value is PairingMode.Open)
            call.respondText(Codec.encode(info), ContentType.Application.Json)
        }
    }

    /**
     * One pairing exchange of the [desk] per socket: each binary frame goes to it, and each message it
     * answers with goes back as one frame. The socket closes when the exchange is over, whoever ended it
     * (it paired or failed, it went silent, pairing mode closed); [PairingDesk.Exchange.end] runs however
     * the socket ends.
     */
    private fun Route.pair() {
        webSocket(Paths.PAIR) {
            val exchange = desk.begin()
            if (exchange == null) {
                val reason = if (desk.mode.value is PairingMode.Open) PairingFailure.Busy else PairingFailure.Closed
                try {
                    send(Frame.Binary(true, PairingWire.failed(reason)))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The remote is gone already.
                }
                end()
                return@webSocket
            }
            // Held while a message is taken and its answers go out, so the socket never closes between them.
            val answering = Mutex()
            try {
                untilOneEnds(
                    first = {
                        for (frame in incoming) {
                            if (frame !is Frame.Binary) break
                            val message = frame.readBytes()
                            answering.withLock { exchange.receive(message).forEach { send(Frame.Binary(true, it)) } }
                            if (exchange.over) break
                        }
                    },
                    onStart = {},
                    {
                        // The desk can end it with no message from this socket: silence, or pairing mode closing.
                        while (!exchange.over) delay(OVER_POLL)
                        answering.withLock { }
                    },
                )
            } finally {
                exchange.end()
            }
            end()
        }
    }

    private fun Route.control() {
        webSocket(Paths.CONTROL) {
            sockets.incrementAndGet()
            // Completes only when the handler and every coroutine it started have ended.
            coroutineContext.job.invokeOnCompletion { sockets.decrementAndGet() }
            val link = door.open(this, SessionChannel.Control) ?: return@webSocket end()
            val lastSent = LastSent()
            val requests = Channel<Request>(REQUEST_QUEUE)
            runSession(
                link,
                onStart = { controller.onRemoteConnected() },
                { sendStates(link, lastSent) },
                { answerRequests(link, requests, lastSent) },
                { readRequests(link, requests, lastSent) },
            )
            end()
        }
    }

    /**
     * The camera picture: each frame as one sealed message. The socket watches from its handshake until
     * its handler ends, however it ends (a close frame, a dropped connection, a missed ping, its remote
     * removed), so [CameraWatchers.joined] and [CameraWatchers.left] come exactly once each.
     */
    private fun Route.camera() {
        webSocket(Paths.CAMERA) {
            val link = door.open(this, SessionChannel.Camera) ?: return@webSocket end()
            var watching = false
            try {
                runSession(
                    link,
                    onStart = {
                        watchers.joined()
                        watching = true
                    },
                    { sendFrames(link) },
                    { readUntilTheEnd(link) },
                )
            } finally {
                if (watching) watchers.left()
            }
            end()
        }
    }

    /**
     * The sound of the car. The socket collects [SoundFeed.chunks] from its handshake until its handler
     * ends, and that is what keeps the microphone on.
     */
    private fun Route.audio() {
        webSocket(Paths.AUDIO) {
            val link = door.open(this, SessionChannel.Audio) ?: return@webSocket end()
            runSession(
                link,
                onStart = {},
                { sound.chunks.collect { link.send(it) } },
                { readUntilTheEnd(link) },
            )
            end()
        }
    }

    /**
     * A remote copying videos: each request gets its one reply before the next is read, so a remote that
     * does not take its replies holds up only itself. The file asked for last stays open between pieces.
     */
    private fun Route.files() {
        webSocket(Paths.FILES) {
            val link = door.open(this, SessionChannel.Files) ?: return@webSocket end()
            var openId: String? = null
            var open: OpenVideo? = null
            suspend fun fileOf(id: String): OpenVideo? {
                if (openId != id) {
                    open?.close()
                    openId = null
                    open = files.open(id)
                    openId = id
                }
                return open
            }
            try {
                runSession(link, onStart = {}, {
                    for (frame in incoming) {
                        val request = FileCodec.decodeRequest(link.open(frame) ?: break) ?: break
                        val reply = try {
                            withContext(Dispatchers.IO) {
                                when (request) {
                                    FileRequest.List -> FileReply.Listing(files.entries())
                                    is FileRequest.Piece -> if (request.from < 0) null else fileOf(request.id)?.let { FileReply.Piece(it.read(request.from, FILE_PIECE_BYTES)) }
                                    is FileRequest.Sum -> fileOf(request.id)?.let { FileReply.Sum(sumOf(it)) }
                                } ?: FileReply.Gone
                            }
                        } catch (e: IOException) {
                            openId = null // a file that went away is looked for afresh
                            open?.close()
                            open = null
                            FileReply.Gone
                        }
                        link.send(FileCodec.encode(reply))
                    }
                })
            } finally {
                open?.close()
            }
            end()
        }
    }

    private suspend fun sumOf(file: OpenVideo): String {
        val sum = SystemCrypto.sha256()
        var at = 0L
        while (true) {
            currentCoroutineContext().ensureActive() // the remote may be gone long before the end of a film
            val bytes = file.read(at, SUM_READ_BYTES)
            if (bytes.isEmpty()) return sum.digest().toHexString()
            sum.add(bytes)
            at += bytes.size
        }
    }

    /**
     * Ends this socket: a close frame if it goes out within [CLOSE_GRACE], then the connection itself,
     * so a peer that never answers the close, or never reads, is not kept.
     */
    private suspend fun DefaultWebSocketServerSession.end() {
        withTimeoutOrNull(CLOSE_GRACE) { close() }
        cancel()
    }

    /**
     * Runs a session's [parts] until the first one ends, next to a watch that ends the session once the
     * registry no longer holds its remote with the key the session was made from (removed, forgotten
     * with all the others, or paired again). The watch looks before anything else starts, so a remote
     * removed since its handshake is sent nothing, and [onStart] is not called for it.
     */
    private suspend fun runSession(link: SealedSocket, onStart: () -> Unit, vararg parts: suspend () -> Unit) =
        untilOneEnds(first = { registry.remotes.first { !link.isPairedIn(it) } }, onStart = onStart, *parts)

    /**
     * Runs [first], then (unless it ended at once) [onStart] and the [rest], side by side until the first
     * of them ends, however it ends; then cancels the others and waits for them. [first] runs in this
     * thread up to its first suspension, before anything else starts. A part that fails (a send to a
     * remote that is gone) ends this socket only.
     */
    private suspend fun untilOneEnds(
        first: suspend () -> Unit,
        onStart: () -> Unit = {},
        vararg rest: suspend () -> Unit,
    ) = coroutineScope {
        val ended = CompletableDeferred<Unit>()
        fun run(part: suspend () -> Unit, start: CoroutineStart) = launch(start = start) {
            try {
                part()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A remote that went away ends its socket quietly; anything else is worth a line, with
                // its kind only: a message could carry what the remote sent.
                if (!e.isConnectionEnd()) log("server: a socket ended on ${e::class.java.name}")
            } finally {
                ended.complete(Unit)
            }
        }
        run(first, CoroutineStart.UNDISPATCHED)
        if (!ended.isCompleted) {
            onStart()
            rest.forEach { run(it, CoroutineStart.DEFAULT) }
        }
        ended.await()
        coroutineContext.cancelChildren()
    }

    private fun Exception.isConnectionEnd(): Boolean =
        this is IOException || this is ClosedReceiveChannelException || this is ClosedSendChannelException

    /**
     * The socket's one read loop. A command goes to the controller; library and thumbnail requests wait
     * for the worker, at most [REQUEST_QUEUE] of them (more are dropped). A frame that does not open, or
     * a text frame, ends the socket unanswered: an answer would tell a forger which of its tries came
     * close.
     */
    private suspend fun DefaultWebSocketServerSession.readRequests(
        link: SealedSocket,
        requests: SendChannel<Request>,
        lastSent: LastSent,
    ) {
        for (frame in incoming) {
            val plain = link.open(frame) ?: return
            when (val request = Codec.decodeRequest(plain)) {
                null -> {
                    link.send(Codec.encode(Reply.Error(Reply.Error.BAD_MESSAGE)))
                    lastSent.mark()
                }
                is Request.Cmd -> controller.handle(request.command, Source.Remote)
                else -> requests.trySend(request)
            }
        }
    }

    /** Answers library and thumbnail requests one at a time, in order; the state sender never waits for them. */
    private suspend fun answerRequests(link: SealedSocket, requests: ReceiveChannel<Request>, lastSent: LastSent) {
        for (request in requests) {
            val reply = when (request) {
                Request.GetLibrary -> Reply.Library(controller.library())
                is Request.GetThumb -> thumbReply(request.videoId, thumbnail(request.videoId))
                is Request.Cmd -> continue // never queued
            }
            link.send(Codec.encode(reply))
            lastSent.mark()
        }
    }

    /** The video's picture, or null when there is none, the id could name another file, or the lookup fails. */
    private suspend fun thumbnail(id: String): ByteArray? {
        if (id.isEmpty() || '/' in id || '\\' in id || ".." in id) return null
        return try {
            thumb(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** Nothing is expected from the remote on a camera or sound socket: this only notices the end, or a frame that does not open. */
    private suspend fun DefaultWebSocketServerSession.readUntilTheEnd(link: SealedSocket) {
        for (frame in incoming) link.open(frame) ?: return
    }

    /**
     * Holds only the newest frame for this socket: a slow remote skips frames, and never makes this
     * or any other socket queue them. A frame over [CAMERA_MAX_FRAME_BYTES] is dropped before it is
     * sealed, not split (the remote would close the socket on it), and the first one is logged.
     */
    private suspend fun DefaultWebSocketServerSession.sendFrames(link: SealedSocket) {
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
                link.send(jpeg)
            }
        } finally {
            listener.cancel()
        }
    }

    /** When a socket was last sent anything; the state sender, the worker and the error replies all write it. */
    private class LastSent {
        @Volatile private var at = TimeSource.Monotonic.markNow()
        fun mark() { at = TimeSource.Monotonic.markNow() }
        fun idle(): Duration = at.elapsedNow()
    }

    /**
     * The current state, then every later one; a slow socket skips states in between. When nothing
     * has been sent for [heartbeat], the current state goes out again. This is the only state writer
     * of the socket.
     */
    private suspend fun sendStates(link: SealedSocket, lastSent: LastSent) {
        var sent: PlayerState? = null
        while (true) {
            val wait = (heartbeat - lastSent.idle()).coerceAtLeast(Duration.ZERO)
            val next = withTimeoutOrNull(wait) { controller.state.first { it != sent } } ?: controller.state.value
            link.send(Codec.encode(Reply.State(next)))
            lastSent.mark()
            sent = next
        }
    }

    private companion object {
        /** What a remote may send in one message (its requests are a few hundred bytes); not the camera limit. */
        const val SUM_READ_BYTES = 1024 * 1024
        const val MAX_INCOMING_FRAME_BYTES = 64L * 1024
        const val MAX_REFUSED_LOGGED = 256
        const val GRACE_MS = 100L
        const val TIMEOUT_MS = 500L

        /** Library and thumbnail requests waiting for a socket's worker. */
        const val REQUEST_QUEUE = 8

        /** How long a socket that is ending waits for its close frame to go out. */
        val CLOSE_GRACE = 1.seconds

        /** How often a pairing socket looks whether the desk ended its exchange. */
        val OVER_POLL = 100.milliseconds
    }
}
