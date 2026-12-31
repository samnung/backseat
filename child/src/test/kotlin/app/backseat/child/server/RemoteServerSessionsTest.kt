package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSound
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.Paths
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.RemoteHandshake
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.get
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.atomic.AtomicInteger
import io.ktor.client.engine.cio.CIO as ClientCIO

/** What [app.backseat.child.power.StayAwake] is told of the server's remotes, on a real port. */
class RemoteServerSessionsTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sound = FakeSound()
    private val asked = AtomicInteger()
    @Volatile private var allowed = true
    private val camera = FakeCamera()
    private val store = FakeStore().apply { pin = "1234" }
    private val registry = RemoteRegistry(store)
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
    private val pairing: Pairing = registry.pairByHand()
    private val port = freePort()
    private val client = HttpClient(ClientCIO) { install(WebSockets) }
    private val remote = TestRemote(client, "ws://127.0.0.1:$port")
    private val controller = CarController(FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), store, FakeSource(), camera, scope)
    private val server = RemoteServer(
        controller, camera, controller.cameraWatchers, thumb = { null }, registry = registry, desk = desk, sound = sound,
        peerAllowed = { allowed }, asked = { asked.incrementAndGet() },
    ).also { it.start(port) }

    @After fun tearDown() {
        client.close()
        server.stop()
        scope.cancel()
    }

    @Test fun everyQuestionCountsAlsoFromAStranger() = runBlocking<Unit> {
        assertEquals(200, client.get("http://127.0.0.1:$port${Paths.PING}").status.value)
        assertEquals(1, asked.get())
        assertEquals("but only a paired remote is a session", 0, server.sessions.value)
    }

    @Test fun aPeerFromOutsideDoesNotCount() = runBlocking<Unit> {
        allowed = false
        assertEquals(403, client.get("http://127.0.0.1:$port${Paths.PING}").status.value)
        assertEquals(0, asked.get())
    }

    @Test fun sessionsOfEveryKindCountFromReadyToTheirEnd() = runBlocking<Unit> {
        val sound = remote.audio(pairing)
        eventually("one") { server.sessions.value == 1 }
        val control = remote.socket(Paths.CONTROL)
        val handshake = RemoteHandshake(pairing, Channel.Control)
        control.sendBinary(handshake.hello())
        val established = handshake.receive(checkNotNull(control.nextBinary())) as RemoteHandshake.Result.Established
        assertEquals("not before Ready", 1, server.sessions.value)
        control.sendBinary(established.ready)
        eventually("two") { server.sessions.value == 2 }
        control.cancel() // the connection just goes
        eventually("one is left") { server.sessions.value == 1 }
        registry.remove(pairing.remoteId)
        sound.awaitClosed()
        eventually("none") { server.sessions.value == 0 }
    }
}
