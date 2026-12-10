package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.core.video
import app.backseat.protocol.Codec
import app.backseat.protocol.Command
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.ServerMessage
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.milliseconds
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Real sockets through Ktor's `testApplication`; the controller runs on a real dispatcher. */
class RemoteServerTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val thumbs = mutableMapOf<String, ByteArray>()
    private val thumbRequests = mutableListOf<String>()

    private val engine = FakeEngine()
    private val camera = FakeCamera()

    private val controller = CarController(
        engine = engine,
        device = FakeDevice(volume = 5, volumeMax = 15),
        store = FakeStore(),
        source = FakeSource(),
        camera = camera,
        scope = scope,
    )

    private val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { id ->
        synchronized(thumbRequests) { thumbRequests += id }
        thumbs[id]
    })

    @After fun tearDown() = scope.cancel()

    private fun run(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { with(server) { routes() } }
        block()
    }

    private suspend fun ApplicationTestBuilder.remote(): DefaultClientWebSocketSession =
        createClient { install(WebSockets) }.webSocketSession("/control")

    private suspend fun DefaultClientWebSocketSession.next(): ServerMessage = withTimeout(TIMEOUT_MS) {
        val frame = incoming.receive() as Frame.Text
        checkNotNull(Codec.decodeServerMessage(frame.readText()))
    }

    private suspend fun DefaultClientWebSocketSession.nextState() = (next() as ServerMessage.State).state

    /** Reads states until one has [volume]; states in between may have been skipped. */
    private suspend fun DefaultClientWebSocketSession.awaitVolume(volume: Int) {
        while (true) {
            if (nextState().volume == volume) return
        }
    }

    private suspend fun DefaultClientWebSocketSession.send(command: Command) =
        send(Frame.Text(Codec.encode(command)))

    @Test fun pingAnswers() = run {
        val response = client.get("/ping")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("backseat ok", response.bodyAsText())
    }

    @Test fun controlSendsFullStateOnConnect() = run {
        val state = remote().nextState()
        assertEquals(PROTOCOL_VERSION, state.protocolVersion)
        assertEquals(5, state.volume)
    }

    @Test fun commandReachesEveryRemote() = run {
        val a = remote()
        val b = remote()
        a.nextState()
        b.nextState()
        a.send(Command.VolumeStep(1))
        a.awaitVolume(6)
        b.awaitVolume(6)
    }

    @Test fun commandsApplyInArrivalOrder() = run {
        val a = remote()
        val b = remote()
        a.send(Command.VolumeStep(1))
        b.send(Command.VolumeStep(1))
        a.awaitVolume(7)
        b.awaitVolume(7)
    }

    @Test fun commandsOnOneSocketApplyInOrderAndTheLastWins() = run {
        controller.refreshLibrary()
        val a = remote()
        a.nextState()
        a.send(Command.PlayVideo("a"))
        a.send(Command.SeekTo(10_000))
        a.send(Command.SeekTo(20_000))
        a.send(Command.SeekTo(30_000))
        do {
            val position = a.nextState().positionMs
        } while (position != 30_000L)
        assertEquals(listOf(10_000L, 20_000L, 30_000L), engine.seeks.toList())
    }

    @Test fun badFrameGetsErrorAndSocketSurvives() = run {
        val a = remote()
        a.nextState()
        a.send(Frame.Text("garbage"))
        assertEquals(ServerMessage.Error("bad_message"), a.next())
        a.send(Command.VolumeStep(1))
        a.awaitVolume(6)
    }

    @Test fun wellFormedJsonOfUnknownTypeIsABadMessage() = run {
        val a = remote()
        a.nextState()
        a.send(Frame.Text("""{"type":"Explode"}"""))
        assertEquals(ServerMessage.Error("bad_message"), a.next())
    }

    @Test fun binaryFrameIsIgnoredAndSocketSurvives() = run {
        val a = remote()
        a.nextState()
        a.send(Frame.Binary(true, byteArrayOf(1, 2, 3)))
        a.send(Command.VolumeStep(1))
        // The next message is the new state, not an error.
        assertEquals(6, a.nextState().volume)
    }

    @Test fun badFrameOnOneSocketDoesNotTouchTheOthers() = run {
        val a = remote()
        val b = remote()
        a.nextState()
        b.nextState()
        a.send(Frame.Text("garbage"))
        assertEquals(ServerMessage.Error("bad_message"), a.next())
        b.send(Command.VolumeStep(1))
        b.awaitVolume(6)
        a.awaitVolume(6)
    }

    @Test fun silentRemoteDoesNotBlockOthers() = run {
        remote() // connects and never reads
        val b = remote()
        b.nextState()
        repeat(25) {
            b.send(Command.VolumeStep(1))
            b.send(Command.VolumeStep(-1))
        }
        b.send(Command.VolumeStep(2))
        withTimeout(1_000) { b.awaitVolume(7) }
    }

    @Test fun droppedRemoteIsForgotten() = run {
        val a = remote()
        val b = remote()
        a.nextState()
        b.nextState()
        a.close()
        b.send(Command.VolumeStep(1))
        b.awaitVolume(6)
        // A new remote still gets the current state.
        assertEquals(6, remote().nextState().volume)
    }

    @Test fun everySocketHasOneSenderAndItEndsWithTheSocket() = run {
        assertEquals(0, server.controlSockets)
        val a = remote()
        val b = remote()
        a.nextState()
        b.nextState()
        awaitCondition("two senders") { server.controlSockets == 2 }
        a.close()
        awaitCondition("A's sender cancelled") { server.controlSockets == 1 }
        repeat(5) { remote().apply { nextState(); close() } } // reconnecting remotes
        awaitCondition("only B's sender left") { server.controlSockets == 1 }
    }

    @Test fun libraryListsSections() = run {
        controller.refreshLibrary()
        val response = client.get("/library")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Application.Json, response.contentType()?.withoutParameters())
        val library = checkNotNull(Codec.decodeLibrary(response.bodyAsText()))
        assertEquals(1, library.sections.size)
        assertEquals(3, library.sections.single().videos.size)
    }

    @Test fun thumbServesJpeg() = run {
        thumbs["a"] = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        val response = client.get("/thumb/a")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Image.JPEG, response.contentType()?.withoutParameters())
        assertArrayEquals(thumbs["a"], response.bodyAsBytes())
    }

    @Test fun unknownThumbIs404() = run {
        assertEquals(HttpStatusCode.NotFound, client.get("/thumb/nope").status)
    }

    @Test fun thumbIdWithPathSeparatorsOrDotsIs404AndNeverReachesTheLookup() = run {
        thumbs["a/b"] = byteArrayOf(1)
        thumbs[".."] = byteArrayOf(1)
        for (path in listOf("/thumb/a%2Fb", "/thumb/..", "/thumb/%2E%2E", "/thumb/a%5Cb", "/thumb/..%2F..%2Fetc")) {
            assertEquals(path, HttpStatusCode.NotFound, client.get(path).status)
        }
        assertTrue(synchronized(thumbRequests) { thumbRequests.isEmpty() })
    }

    @Test fun failingThumbLookupIs404AndServerSurvives() {
        val failing = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { throw IllegalStateException("boom") })
        testApplication {
            application { with(failing) { routes() } }
            assertEquals(HttpStatusCode.NotFound, client.get("/thumb/a").status)
            assertEquals("backseat ok", client.get("/ping").bodyAsText())
        }
    }

    @Test fun startServesOnARealPortAndStopReleasesIt() {
        val port = ServerSocket(0).use { it.localPort }
        server.start(port)
        try {
            assertEquals("backseat ok", URL("http://127.0.0.1:$port/ping").readText())
        } finally {
            server.stop()
        }
        awaitCondition("the port is free again") {
            try {
                ServerSocket(port).close()
                true
            } catch (_: java.io.IOException) {
                false
            }
        }
    }

    @Test fun startOnABusyPortThrowsAndLeavesTheControllerAlone() {
        ServerSocket(0).use { busy ->
            assertThrows(Exception::class.java) { server.start(busy.localPort) }
        }
        server.stop() // harmless after a failed start
        controller.handle(Command.VolumeStep(1))
        val port = ServerSocket(0).use { it.localPort }
        server.start(port) // and the same instance can start again
        try {
            assertNotNull(URL("http://127.0.0.1:$port/library").readText())
        } finally {
            server.stop()
        }
    }

    // --- Real sockets: remotes that go silent -------------------------------------------------

    /** Polls [condition] until it holds or five seconds pass. */
    private fun awaitCondition(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("timed out waiting for: $what")
            Thread.sleep(5)
        }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /** A remote that does the WebSocket handshake with a tiny receive buffer and then never reads or answers. */
    private fun silentRemote(port: Int): Socket {
        val socket = Socket()
        try {
            socket.receiveBufferSize = 1024
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.getOutputStream().apply {
                write(
                    ("GET /control HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(),
                )
                flush()
            }
            // Read the response head byte by byte, so no frame is consumed.
            val head = StringBuilder()
            val input = socket.getInputStream()
            socket.soTimeout = 2_000
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                check(b >= 0) { "closed during handshake" }
                head.append(b.toChar())
            }
            check(head.startsWith("HTTP/1.1 101")) { head.toString() }
            return socket
        } catch (e: Throwable) {
            socket.close()
            throw e
        }
    }

    /** A healthy remote on the JDK's WebSocket client, which answers pings by itself. */
    private class Peer(port: Int) {
        val texts = LinkedBlockingQueue<String>()
        @Volatile var closed = false
        private val partial = StringBuilder()
        private val socket: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(
                URI("ws://127.0.0.1:$port/control"),
                object : WebSocket.Listener {
                    override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                        partial.append(data)
                        if (last) {
                            texts.add(partial.toString())
                            partial.setLength(0)
                        }
                        ws.request(1)
                        return null
                    }

                    override fun onClose(ws: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
                        closed = true
                        return null
                    }

                    override fun onError(ws: WebSocket, error: Throwable) {
                        closed = true
                    }
                },
            ).get(5, TimeUnit.SECONDS)

        fun send(command: Command) {
            socket.sendText(Codec.encode(command), true).get(5, TimeUnit.SECONDS)
        }

        /** Reads states until one has [volume]; fails if none arrives within [timeoutMs] of the last frame. */
        fun awaitVolume(volume: Int, timeoutMs: Long = TIMEOUT_MS) {
            while (true) {
                val text = texts.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: fail("no state with volume $volume")
                val message = Codec.decodeServerMessage(text as String)
                if (message is ServerMessage.State && message.state.volume == volume) return
            }
        }

        fun close() {
            socket.abort()
        }
    }

    /** A controller playing a video with a 4 KB title, so that every state is big and a few thousand fill any socket buffer. */
    private fun bigStateController(): CarController {
        val big = CarController(
            engine = FakeEngine(),
            device = FakeDevice(volume = 5, volumeMax = 15),
            store = FakeStore(),
            source = FakeSource(listOf(video("a").copy(displayName = "t".repeat(4_000) + ".mp4"))),
            camera = camera,
            scope = scope,
        )
        kotlinx.coroutines.runBlocking { big.refreshLibrary() }
        return big
    }

    @Test fun remoteThatNeverReadsDoesNotDelayOthers() {
        val big = bigStateController()
        val port = freePort()
        val real = RemoteServer(big, camera, big.cameraWatchers, thumb = { null })
        real.start(port)
        var silent: Socket? = null
        var healthy: Peer? = null
        try {
            silent = silentRemote(port)
            healthy = Peer(port).also { it.awaitVolume(5) }
            awaitCondition("both senders") { real.controlSockets == 2 }
            healthy.send(Command.PlayVideo("a"))
            // About 10000 states of 4 KB each: far more than the silent socket's buffers hold.
            repeat(5_000) {
                healthy.send(Command.VolumeStep(1))
                healthy.send(Command.VolumeStep(-1))
            }
            healthy.send(Command.VolumeStep(2))
            healthy.awaitVolume(7, timeoutMs = 1_000)
            assertEquals(2, real.controlSockets) // the silent one is still connected, and still just waiting
        } finally {
            healthy?.close()
            silent?.close()
            real.stop()
        }
    }

    @Test fun remoteThatStopsAnsweringPingsIsDroppedAndOthersKeepWorking() {
        val port = freePort()
        val real = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, pingPeriod = 100.milliseconds, pingTimeout = 300.milliseconds)
        real.start(port)
        var silent: Socket? = null
        var healthy: Peer? = null
        try {
            silent = silentRemote(port)
            healthy = Peer(port).also { it.awaitVolume(5) }
            awaitCondition("both senders") { real.controlSockets == 2 }
            awaitCondition("the silent remote is dropped") { real.controlSockets == 1 }
            assertTrue(!healthy.closed)
            healthy.send(Command.VolumeStep(1))
            healthy.awaitVolume(6)
            assertTrue(!healthy.closed)
        } finally {
            healthy?.close()
            silent?.close()
            real.stop()
        }
    }

    @Test fun quietSocketGetsTheSameStateAgainEveryHeartbeat() {
        val port = freePort()
        val real = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, heartbeat = 100.milliseconds)
        real.start(port)
        var peer: Peer? = null
        try {
            peer = Peer(port)
            val times = mutableListOf<Long>()
            val frames = mutableListOf<String>()
            while (frames.size < 5) {
                val frame = peer.texts.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                assertNotNull("heartbeat stopped after ${frames.size} frames", frame)
                frames.add(frame!!)
                times += System.nanoTime()
            }
            assertEquals("every frame is the same State", 1, frames.toSet().size)
            assertEquals(5, (Codec.decodeServerMessage(frames[0]) as ServerMessage.State).state.volume)
            // Frames 2..5 are heartbeats: about 100 ms apart, never back to back.
            times.zipWithNext { a, b -> (b - a) / 1_000_000 }.forEach { assertTrue("gap $it ms", it in 60..400) }
        } finally {
            peer?.close()
            real.stop()
        }
    }

    @Test fun noHeartbeatWhileStatesKeepChanging() {
        val port = freePort()
        // 300 ms heartbeat, a change every 40 ms: a heartbeat that fired regardless of changes would
        // add duplicates over the 8 steps (about 320 ms), while a pause of a busy test machine would
        // need to pass 260 ms to add one by itself.
        val real = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, heartbeat = 300.milliseconds)
        real.start(port)
        var peer: Peer? = null
        try {
            peer = Peer(port)
            val steps = 8
            val frames = mutableListOf<Int>() // the volume of every State frame, in arrival order
            fun record(text: String) {
                frames += (Codec.decodeServerMessage(text) as ServerMessage.State).state.volume
            }
            fun drain(waitMs: Long) {
                while (true) record(peer.texts.poll(waitMs, TimeUnit.MILLISECONDS) ?: return)
            }
            // The first frame (volume 5), however long the connection took.
            record(peer.texts.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: throw AssertionError("no first state"))
            repeat(steps) {
                peer.send(Command.VolumeStep(1))
                val until = System.nanoTime() + 40_000_000L
                while (System.nanoTime() < until) drain(1)
            }
            drain(30)
            assertEquals(5, frames.first())
            assertEquals(5 + steps, frames.last())
            // Every frame is a distinct state: no repeats at all while the state kept changing.
            assertEquals("frames $frames", frames.distinct().size, frames.size)
            assertTrue("frames $frames", frames.size <= steps + 1)
        } finally {
            peer?.close()
            real.stop()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
