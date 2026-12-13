package app.backseat.child

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.child.server.RemoteServer
import app.backseat.child.server.freePort
import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.PairOutcome
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/**
 * The one frame limit, end to end: the real server and the real remote connector, paired with the
 * player's code. A frame at the limit or just under it reaches the remote, sealed; one just over it is
 * dropped by the server, so the remote's socket (which would close on it) stays open.
 */
class CameraFrameLimitTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val controller = CarController(FakeEngine(), FakeDevice(), FakeStore(), FakeSource(), camera, scope)
    private val registry = RemoteRegistry(FakeStore())
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
    private val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, registry, desk)
    private val port = freePort()
    private val connector = KtorConnector(CIO.create(), port)

    @After fun tearDown() {
        server.stop()
        scope.cancel()
        connector.close()
    }

    @Test fun framesUpToTheSharedLimitArriveAndOneJustOverDoesNot() = runBlocking<Unit> {
        server.start(port)
        desk.open()
        withTimeout(10_000) {
            val code = (desk.mode.value as PairingMode.Open).code
            val pairing = (connector.pair("127.0.0.1", code, "Test phone") as PairOutcome.Paired).pairing
            val received = Channel<ByteArray>(Channel.UNLIMITED)
            var ended = false
            val collector = scope.launch {
                connector.camera("127.0.0.1", pairing).collect { received.send(it) }
                ended = true
            }
            while (camera.frameCollectors == 0) delay(10)

            camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES - 1) { 1 })
            assertEquals(CAMERA_MAX_FRAME_BYTES - 1, received.receive().size)

            camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES + 1) { 2 })
            delay(300) // time enough for it to arrive, if it were sent
            assertNull(received.tryReceive().getOrNull())
            assertTrue("the remote's socket is still open", !ended && collector.isActive)

            camera.emitFrame(ByteArray(CAMERA_MAX_FRAME_BYTES) { 3 })
            val atTheLimit = received.receive()
            assertEquals(CAMERA_MAX_FRAME_BYTES, atTheLimit.size)
            assertEquals(3, atTheLimit.first().toInt())
            collector.cancel()
        }
    }
}
