package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.protocol.Codec
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.protocol.ServerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.time.Duration.Companion.milliseconds
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** `/camera` and the camera side of `/control`, on a real port, with a fake camera feed. */
class RemoteServerCameraTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val store = FakeStore().apply { pin = "1234" }
    private val port = ServerSocket(0).use { it.localPort }
    private val running = mutableListOf<RemoteServer>()
    private val peers = mutableListOf<Peer>()
    private val raw = mutableListOf<Socket>()

    @After fun tearDown() {
        peers.forEach { it.abort() }
        raw.forEach { it.close() }
        running.forEach { it.stop() }
        scope.cancel()
    }

    private fun controller(cameraIdleMs: Long = 30_000) = CarController(
        engine = FakeEngine(),
        device = FakeDevice(volume = 5, volumeMax = 15),
        store = store,
        source = FakeSource(),
        camera = camera,
        scope = scope,
        cameraIdleMs = cameraIdleMs,
    )

    /** Starts a server for [controller] on [port], with ping settings the tests can shorten. */
    private fun serve(
        controller: CarController,
        pingPeriod: kotlin.time.Duration = 5_000.milliseconds,
        pingTimeout: kotlin.time.Duration = 10_000.milliseconds,
    ): RemoteServer {
        val server = RemoteServer(
            controller,
            camera = camera,
            watchers = controller.cameraWatchers,
            thumb = { null },
            pingPeriod = pingPeriod,
            pingTimeout = pingTimeout,
        )
        server.start(port)
        running += server
        return server
    }

    private fun cameraPeer() = Peer(port, "/camera").also { peers += it }
    private fun controlPeer() = Peer(port, "/control").also { peers += it }

    @Test fun cameraSocketReceivesBinaryFrames() {
        serve(controller())
        val peer = cameraPeer()
        awaitCondition("the socket listens to the feed") { camera.frameCollectors == 1 }
        val emitted = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5), byteArrayOf(6, 7, 8, 9))
        emitted.forEach { camera.emitFrame(it) }
        val received = mutableListOf<ByteArray>()
        while (received.lastOrNull()?.contentEquals(emitted.last()) != true) {
            received += peer.binaries.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: throw AssertionError("the last frame did not arrive")
        }
        assertArrayEquals(emitted.last(), received.last())
        // Whatever arrived before it is from the feed, in order; frames in between may be skipped.
        val indices = received.map { r -> emitted.indexOfFirst { it.contentEquals(r) } }
        assertTrue("received $indices", indices.all { it >= 0 } && indices == indices.sorted())
        assertTrue(peer.texts.isEmpty())
    }

    @Test fun everyCameraSocketGetsTheFrames() {
        serve(controller())
        val a = cameraPeer()
        val b = cameraPeer()
        awaitCondition("both sockets listen") { camera.frameCollectors == 2 }
        camera.emitFrame(byteArrayOf(42))
        assertArrayEquals(byteArrayOf(42), a.binaries.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertArrayEquals(byteArrayOf(42), b.binaries.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS))
    }

    @Test fun watcherCountFollowsSockets() {
        val controller = controller()
        serve(controller)
        val watchers = controller.cameraWatchers
        val a = cameraPeer()
        awaitCondition("one watcher") { watchers.count == 1 }
        val b = cameraPeer()
        awaitCondition("two watchers") { watchers.count == 2 }
        a.close() // a proper close frame
        awaitCondition("A left") { watchers.count == 1 }
        b.abort() // the connection just goes
        awaitCondition("B left") { watchers.count == 0 }
        awaitCondition("no frame collectors left") { camera.frameCollectors == 0 }
        // Each socket left exactly once: a third watcher is counted as one.
        cameraPeer()
        awaitCondition("one watcher again") { watchers.count == 1 }
        Thread.sleep(200)
        assertEquals(1, watchers.count)
    }

    @Test fun silentCameraSocketIsDroppedByThePingTimeoutAndLeavesOnce() {
        val controller = controller()
        serve(controller, pingPeriod = 100.milliseconds, pingTimeout = 300.milliseconds)
        val healthy = cameraPeer()
        raw += silentRemote(port, "/camera")
        awaitCondition("two watchers") { controller.cameraWatchers.count == 2 }
        awaitCondition("the silent one is dropped") { controller.cameraWatchers.count == 1 }
        Thread.sleep(500)
        assertEquals(1, controller.cameraWatchers.count)
        assertFalse(healthy.closed)
        awaitCondition("the healthy one listens") { camera.frameCollectors == 1 }
        camera.emitFrame(byteArrayOf(7))
        assertArrayEquals(byteArrayOf(7), healthy.binaries.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS))
    }

    @Test fun cameraSocketThatNeverReadsDoesNotDelayOthers() {
        val controller = controller()
        serve(controller)
        raw += silentRemote(port, "/camera")
        val healthy = cameraPeer()
        awaitCondition("both listen") { camera.frameCollectors == 2 }
        // 3000 frames of 30 KB: far more than the silent socket's buffers hold.
        repeat(3_000) { i ->
            camera.emitFrame(ByteArray(30_000).also { it[0] = (i % 100).toByte() })
            if (i % 50 == 0) Thread.sleep(1)
        }
        val last = byteArrayOf(-1, -2, -3)
        camera.emitFrame(last)
        while (true) {
            val frame = healthy.binaries.poll(2_000, TimeUnit.MILLISECONDS) ?: throw AssertionError("the last frame did not arrive")
            if (frame.contentEquals(last)) break
        }
        assertEquals(2, controller.cameraWatchers.count) // the silent one is still connected
    }

    @Test fun frameLargerThanTheFrameLimitIsDropped() {
        serve(controller())
        val peer = cameraPeer()
        awaitCondition("the socket listens") { camera.frameCollectors == 1 }
        camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES + 1))
        Thread.sleep(300) // time enough to send it, if it were sent
        camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES) { 1 }) // exactly the limit goes out
        val frame = peer.binaries.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        assertEquals(CAMERA_MAX_FRAME_BYTES, frame?.size)
        Thread.sleep(200)
        assertNull(peer.binaries.poll())
        assertFalse(peer.closed)
    }

    @Test fun anOversizedFrameIsLoggedOncePerSocket() {
        val logs = java.util.Collections.synchronizedList(mutableListOf<String>())
        val controller = controller()
        val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, log = { logs += it })
        server.start(port)
        running += server
        val a = cameraPeer()
        awaitCondition("the socket listens") { camera.frameCollectors == 1 }
        repeat(3) {
            camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES + 1 + it))
            Thread.sleep(100)
        }
        camera.emitFrame(byteArrayOf(7))
        assertArrayEquals(byteArrayOf(7), a.binaries.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertEquals(logs.toString(), 1, logs.size)
        assertTrue(logs.single(), logs.single().contains("${CAMERA_MAX_FRAME_BYTES + 1}"))
        // A new socket logs its own first one.
        val b = cameraPeer()
        awaitCondition("both sockets listen") { camera.frameCollectors == 2 }
        camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES + 1))
        Thread.sleep(200)
        camera.emitFrame(byteArrayOf(8))
        assertArrayEquals(byteArrayOf(8), b.binaries.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        awaitCondition("one more line") { logs.size == 2 }
    }

    @Test fun controlConnectCallsOnRemoteConnected() {
        val controller = controller()
        serve(controller)
        controller.handle(Command.SetSleep(true))
        controller.handle(Command.SetCamera(false))
        awaitCondition("asleep, camera off") { controller.state.value.let { it.sleeping && !it.cameraOn } }
        val peer = controlPeer()
        peer.awaitState("the camera back on") { it.cameraOn && it.sleeping }
        assertEquals(2, camera.starts)
    }

    @Test fun controlConnectWhileAwakeLeavesTheCameraOff() {
        val controller = controller()
        serve(controller)
        val peer = controlPeer()
        peer.awaitState("the first state") { true }
        Thread.sleep(200)
        assertFalse(controller.state.value.cameraOn)
        assertEquals(0, camera.starts)
    }

    @Test fun cameraTurnsOffWhenTheLastCameraSocketHasBeenGoneForTheIdleTime() {
        val controller = controller(cameraIdleMs = 300)
        serve(controller)
        val peer = cameraPeer()
        awaitCondition("one watcher") { controller.cameraWatchers.count == 1 }
        controller.handle(Command.SetCamera(true))
        awaitCondition("camera on") { controller.state.value.cameraOn }
        Thread.sleep(800) // watched: stays on
        assertTrue(controller.state.value.cameraOn)
        peer.close()
        awaitCondition("camera off after the idle time") { !controller.state.value.cameraOn }
        assertFalse(camera.running)
    }

    // --- Helpers -------------------------------------------------------------------------------

    /** Polls [condition] until it holds or five seconds pass. */
    private fun awaitCondition(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS)
        while (!condition()) {
            if (System.nanoTime() > deadline) fail("timed out waiting for: $what")
            Thread.sleep(5)
        }
    }

    /** A remote that does the WebSocket handshake on [path] with a tiny receive buffer, then never reads or answers. */
    private fun silentRemote(port: Int, path: String): Socket {
        val socket = Socket()
        try {
            socket.receiveBufferSize = 1024
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.getOutputStream().apply {
                write(
                    ("GET $path HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(),
                )
                flush()
            }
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
    private class Peer(port: Int, path: String) {
        val texts = LinkedBlockingQueue<String>()
        val binaries = LinkedBlockingQueue<ByteArray>()
        @Volatile var closed = false
        private val partialText = StringBuilder()
        private val partialBinary = ByteArrayOutputStream()
        private val socket: WebSocket = HttpClient.newHttpClient().newWebSocketBuilder()
            .buildAsync(
                URI("ws://127.0.0.1:$port$path"),
                object : WebSocket.Listener {
                    override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                        partialText.append(data)
                        if (last) {
                            texts.add(partialText.toString())
                            partialText.setLength(0)
                        }
                        ws.request(1)
                        return null
                    }

                    override fun onBinary(ws: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
                        val bytes = ByteArray(data.remaining())
                        data.get(bytes)
                        partialBinary.write(bytes)
                        if (last) {
                            binaries.add(partialBinary.toByteArray())
                            partialBinary.reset()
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

        /** Reads states until one matches [what]. */
        fun awaitState(what: String, matches: (PlayerState) -> Boolean) {
            while (true) {
                val text = texts.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: fail("no state: $what")
                val message = Codec.decodeServerMessage(text as String)
                if (message is ServerMessage.State && matches(message.state)) return
            }
        }

        /** Closes with a close frame. */
        fun close() {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(5, TimeUnit.SECONDS)
        }

        /** Drops the connection without a close frame. */
        fun abort() = socket.abort()
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
