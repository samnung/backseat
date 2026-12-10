package app.backseat.child

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.server.RemoteServer
import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.remote.net.KtorConnector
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
import org.junit.Test
import java.net.ServerSocket

/**
 * The one frame limit, end to end: the real server and the real remote connector. A frame at the
 * limit or just under it reaches the remote; one just over it is dropped by the server, so the
 * remote's socket (which would close on it) stays open.
 */
class CameraFrameLimitTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val controller = CarController(FakeEngine(), FakeDevice(), FakeStore(), FakeSource(), camera, scope)
    private val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null })
    private val port = ServerSocket(0).use { it.localPort }
    private val connector = KtorConnector(CIO.create(), port)

    @After fun tearDown() {
        server.stop()
        scope.cancel()
        connector.close()
    }

    @Test fun framesUpToTheSharedLimitArriveAndOneJustOverDoesNot() = runBlocking<Unit> {
        server.start(port)
        withTimeout(10_000) {
            val received = Channel<ByteArray>(Channel.UNLIMITED)
            var ended = false
            val collector = scope.launch {
                connector.camera("127.0.0.1").collect { received.send(it) }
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
