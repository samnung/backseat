package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.protocol.Command
import app.backseat.protocol.Paths
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.RemoteHandshake
import app.backseat.protocol.secure.SEAL_TAG_BYTES
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import io.ktor.client.engine.cio.CIO as ClientCIO

/** `/v3/camera` and the camera side of `/v3/control`, on a real port, with a fake camera feed. */
class RemoteServerCameraTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val store = FakeStore().apply { pin = "1234" }
    private val registry = RemoteRegistry(store)
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
    private val pairing: Pairing = registry.pairByHand()
    private val port = ServerSocket(0).use { it.localPort }
    private val client = HttpClient(ClientCIO) { install(WebSockets) }
    private val remote = TestRemote(client, "ws://127.0.0.1:$port")
    private val running = mutableListOf<RemoteServer>()
    private val raw = mutableListOf<Socket>()

    @After fun tearDown() {
        raw.forEach { it.close() }
        client.close()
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
        pingPeriod: Duration = 5.seconds,
        pingTimeout: Duration = 10.seconds,
        log: (String) -> Unit = {},
    ): RemoteServer {
        val server = RemoteServer(
            controller,
            camera = camera,
            watchers = controller.cameraWatchers,
            thumb = { null },
            registry = registry,
            desk = desk,
            pingPeriod = pingPeriod,
            pingTimeout = pingTimeout,
            log = log,
        )
        server.start(port)
        running += server
        return server
    }

    @Test fun cameraSocketReceivesTheFeedsFrames() = runBlocking<Unit> {
        serve(controller())
        val peer = remote.camera(pairing)
        eventually("the socket listens to the feed") { camera.frameCollectors == 1 }
        val emitted = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5), byteArrayOf(6, 7, 8, 9))
        emitted.forEach { camera.emitFrame(it) }
        val received = mutableListOf<ByteArray>()
        while (received.lastOrNull()?.contentEquals(emitted.last()) != true) received += peer.nextFrame()
        // Whatever arrived before it is from the feed, in order; frames in between may be skipped.
        val indices = received.map { r -> emitted.indexOfFirst { it.contentEquals(r) } }
        assertTrue("received $indices", indices.all { it >= 0 } && indices == indices.sorted())
        assertEquals(0, peer.unopened)
    }

    @Test fun cameraFramesAreSealed() = runBlocking<Unit> {
        serve(controller())
        val peer = remote.camera(pairing)
        eventually("the socket listens") { camera.frameCollectors == 1 }
        val atTheLimit = ByteArray(CAMERA_MAX_FRAME_BYTES) { (it % 251).toByte() }
        camera.emitFrame(atTheLimit)
        assertArrayEquals(atTheLimit, peer.nextFrame())
        // On the wire it is the cipher text and the tag; only the session's keys open it.
        assertEquals(listOf(CAMERA_MAX_FRAME_BYTES + SEAL_TAG_BYTES), peer.sealedSizes.toList())
        assertEquals(0, peer.unopened)
    }

    @Test fun theCameraCountsAWatcherOnlyAfterReady() = runBlocking<Unit> {
        val controller = controller()
        serve(controller)
        val socket = remote.socket(Paths.CAMERA)
        val handshake = RemoteHandshake(pairing, Channel.Camera)
        socket.sendBinary(handshake.hello())
        val established = handshake.receive(checkNotNull(socket.nextBinary())) as RemoteHandshake.Result.Established
        camera.emitFrame(byteArrayOf(1))
        assertTrue("nothing before Ready", socket.staysQuiet())
        assertEquals(0, controller.cameraWatchers.count)
        assertEquals(0, camera.frameCollectors)
        socket.sendBinary(established.ready)
        eventually("one watcher") { controller.cameraWatchers.count == 1 }
        eventually("the socket listens") { camera.frameCollectors == 1 }
        camera.emitFrame(byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), established.session.open(checkNotNull(socket.nextBinary())))
    }

    @Test fun everyCameraSocketGetsTheFrames() = runBlocking<Unit> {
        serve(controller())
        val a = remote.camera(pairing)
        val b = remote.camera(pairing)
        eventually("both sockets listen") { camera.frameCollectors == 2 }
        camera.emitFrame(byteArrayOf(42))
        assertArrayEquals(byteArrayOf(42), a.nextFrame())
        assertArrayEquals(byteArrayOf(42), b.nextFrame())
    }

    @Test fun watcherCountFollowsSockets() = runBlocking<Unit> {
        val controller = controller()
        serve(controller)
        val watchers = controller.cameraWatchers
        val a = remote.camera(pairing)
        eventually("one watcher") { watchers.count == 1 }
        val b = remote.camera(pairing)
        eventually("two watchers") { watchers.count == 2 }
        a.close() // a proper close frame
        eventually("A left") { watchers.count == 1 }
        b.socket.cancel() // the connection just goes
        eventually("B left") { watchers.count == 0 }
        eventually("no frame collectors left") { camera.frameCollectors == 0 }
        // Each socket left exactly once: a third watcher is counted as one.
        remote.camera(pairing)
        eventually("one watcher again") { watchers.count == 1 }
        delay(QUIET)
        assertEquals(1, watchers.count)
    }

    @Test fun silentCameraSocketIsDroppedByThePingTimeoutAndLeavesOnce() = runBlocking<Unit> {
        val controller = controller()
        serve(controller, pingPeriod = 100.milliseconds, pingTimeout = 300.milliseconds)
        val healthy = remote.camera(pairing)
        raw += silentRemote(port, Paths.CAMERA, pairing)
        eventually("two watchers") { controller.cameraWatchers.count == 2 }
        eventually("the silent one is dropped") { controller.cameraWatchers.count == 1 }
        delay(500)
        assertEquals(1, controller.cameraWatchers.count)
        assertFalse(healthy.isClosed)
        eventually("the healthy one listens") { camera.frameCollectors == 1 }
        camera.emitFrame(byteArrayOf(7))
        assertArrayEquals(byteArrayOf(7), healthy.nextFrame())
    }

    @Test fun cameraSocketThatNeverReadsDoesNotDelayOthers() = runBlocking<Unit> {
        val controller = controller()
        serve(controller)
        raw += silentRemote(port, Paths.CAMERA, pairing)
        val healthy = remote.camera(pairing)
        eventually("both listen") { camera.frameCollectors == 2 }
        // 3000 frames of 30 KB: far more than the silent socket's buffers hold.
        repeat(3_000) { i ->
            camera.emitFrame(ByteArray(30_000).also { it[0] = (i % 100).toByte() })
            if (i % 50 == 0) delay(1)
        }
        val last = byteArrayOf(-1, -2, -3)
        camera.emitFrame(last)
        while (!healthy.nextFrame().contentEquals(last)) continue
        assertEquals(2, controller.cameraWatchers.count) // the silent one is still connected
    }

    @Test fun frameLargerThanTheFrameLimitIsDropped() = runBlocking<Unit> {
        serve(controller())
        val peer = remote.camera(pairing)
        eventually("the socket listens") { camera.frameCollectors == 1 }
        camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES + 1))
        delay(300) // time enough to send it, if it were sent; and the feed keeps only the newest
        camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES) { 1 }) // exactly the limit goes out
        assertEquals(CAMERA_MAX_FRAME_BYTES, peer.nextFrame().size)
        delay(QUIET)
        assertNull(peer.frames.tryReceive().getOrNull())
        assertFalse(peer.isClosed)
        assertEquals("a dropped frame takes no message number", 0, peer.unopened)
    }

    @Test fun anOversizedFrameIsLoggedOncePerSocket() = runBlocking<Unit> {
        val logs = Collections.synchronizedList(mutableListOf<String>())
        serve(controller(), log = { logs += it })
        val a = remote.camera(pairing)
        eventually("the socket listens") { camera.frameCollectors == 1 }
        repeat(3) {
            camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES + 1 + it))
            delay(100)
        }
        camera.emitFrame(byteArrayOf(7))
        assertArrayEquals(byteArrayOf(7), a.nextFrame())
        assertEquals(logs.toString(), 1, logs.size)
        assertTrue(logs.single(), logs.single().contains("${CAMERA_MAX_FRAME_BYTES + 1}"))
        // A new socket logs its own first one.
        val b = remote.camera(pairing)
        eventually("both sockets listen") { camera.frameCollectors == 2 }
        camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES + 1))
        delay(200)
        camera.emitFrame(byteArrayOf(8))
        assertArrayEquals(byteArrayOf(8), b.nextFrame())
        eventually("one more line") { logs.size == 2 }
    }

    @Test fun controlConnectCallsOnRemoteConnected() = runBlocking<Unit> {
        val controller = controller()
        serve(controller)
        controller.handle(Command.SetSleep(true))
        controller.handle(Command.SetCamera(false))
        eventually("asleep, camera off") { controller.state.value.let { it.sleeping && !it.cameraOn } }
        val link = remote.control(pairing)
        while (!link.nextState().let { it.cameraOn && it.sleeping }) continue
        assertEquals(2, camera.starts)
    }

    @Test fun controlConnectWhileAwakeLeavesTheCameraOff() = runBlocking<Unit> {
        val controller = controller()
        serve(controller)
        remote.control(pairing).nextState()
        delay(QUIET)
        assertFalse(controller.state.value.cameraOn)
        assertEquals(0, camera.starts)
    }

    @Test fun cameraTurnsOffWhenTheLastCameraSocketHasBeenGoneForTheIdleTime() = runBlocking<Unit> {
        val controller = controller(cameraIdleMs = 300)
        serve(controller)
        val peer = remote.camera(pairing)
        eventually("one watcher") { controller.cameraWatchers.count == 1 }
        controller.handle(Command.SetCamera(true))
        eventually("camera on") { controller.state.value.cameraOn }
        delay(800) // watched: stays on
        assertTrue(controller.state.value.cameraOn)
        peer.close()
        eventually("camera off after the idle time") { !controller.state.value.cameraOn }
        assertFalse(camera.running)
    }
}
