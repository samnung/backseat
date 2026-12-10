package app.backseat.child

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeBattery
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.server.RemoteServer
import app.backseat.protocol.Command
import app.backseat.protocol.ServerMessage
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.HostStore
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.KtorConnector
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket

/** The real remote (`:remote`) against the real server (`RemoteServer`) over a loopback socket. */
class EndToEndTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val battery = FakeBattery()
    private val controller = CarController(
        engine = FakeEngine(),
        device = FakeDevice(volume = 5, volumeMax = 15),
        store = FakeStore(),
        source = FakeSource(),
        camera = camera,
        scope = scope,
        battery = battery,
    )
    private val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null })
    private val port = ServerSocket(0).use { it.localPort }
    private val connector = KtorConnector(CIO.create(), port)
    private val extraConnectors = mutableListOf<KtorConnector>()

    /** The view model's scope is confined to one thread, as its contract says. */
    private val uiThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val uiScope = CoroutineScope(SupervisorJob() + uiThread)

    @Before fun setUp() = server.start(port)

    @After fun tearDown() {
        server.stop()
        scope.cancel()
        uiScope.cancel()
        uiThread.close()
        connector.close()
        extraConnectors.forEach { it.close() }
    }

    @Test fun volumeStepComesBackAsState() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val link = connector.open("127.0.0.1")
            coroutineScope {
                val volumes = Channel<Int>(Channel.UNLIMITED)
                val reader = launch {
                    link.messages.filterIsInstance<ServerMessage.State>().collect { volumes.trySend(it.state.volume) }
                }
                assertEquals(5, volumes.receive()) // the first frame is the full State
                link.send(Command.VolumeStep(1))
                while (volumes.receive() != 6) { /* states in between may repeat the old volume */ }
                reader.cancel()
            }
        }
    }

    @Test fun theBatteryReachesTheRemote() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val link = connector.open("127.0.0.1")
            coroutineScope {
                val states = Channel<Pair<Int?, Boolean>>(Channel.UNLIMITED)
                val reader = launch {
                    link.messages.filterIsInstance<ServerMessage.State>().collect { states.trySend(it.state.batteryPercent to it.state.charging) }
                }
                assertEquals(null to false, states.receive()) // nothing known yet
                battery.emit(18, charging = true)
                while (states.receive() != (18 to true)) { /* states in between may repeat the old values */ }
                reader.cancel()
            }
        }
    }

    @Test fun pingAndLibraryAndMissingThumbnail() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            assertTrue(connector.ping("127.0.0.1", 1_000))
            assertNotNull(connector.library("127.0.0.1"))
            assertNull(connector.thumb("127.0.0.1", "nope"))
        }
    }

    @Test fun nothingListeningMeansNoPing() = runBlocking<Unit> {
        val closed = ServerSocket(0).use { it.localPort }
        val dead = KtorConnector(CIO.create(), closed).also { extraConnectors += it }
        assertFalse(dead.ping("127.0.0.1", 500))
    }

    @Test fun messagesCompleteWhenTheServerStopsAndSendOnTheDeadLinkDoesNothing() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val link = connector.open("127.0.0.1")
            val reader = async { link.messages.toList() }
            delay(200) // the first State is in
            server.stop()
            assertTrue(reader.await().isNotEmpty()) // completed, did not throw
            link.send(Command.Play) // nothing happens, nothing is thrown
            link.send(Command.Play)
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    @Test fun cancellingTheCollectorClosesTheSocket() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val link = connector.open("127.0.0.1")
            val reader = launch(start = CoroutineStart.ATOMIC) { link.messages.collect { } }
            while (server.controlSockets == 0) delay(10)
            reader.cancelAndJoin()
            while (server.controlSockets != 0) delay(10)
        }
    }

    @Test fun anOpenThatIsCancelledLeavesNoSocketBehind() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            // Cancel at many moments of the handshake; whenever the session finishes anyway, it is closed.
            repeat(40) { millis ->
                withTimeoutOrNull(millis.toLong()) {
                    connector.open("127.0.0.1").messages.collect { }
                }
            }
            delay(300)
            while (server.controlSockets != 0) delay(10)
        }
    }

    @Test fun viewModelConnectsAndShowsTheServersState() = runBlocking<Unit> {
        val store = object : HostStore { override var lastHost: String? = null }
        val vm = RemoteViewModel(connector, Discovery(connector, hosts = listOf("127.0.0.1")), store, uiScope)
        withContext(uiThread) { vm.start() }
        try {
            val ui = withTimeout(TIMEOUT_MS) { vm.ui.first { it.status == ConnectionStatus.Connected && it.library != null } }
            assertEquals(5, ui.player?.volume)
            assertEquals("127.0.0.1", store.lastHost)
            withContext(uiThread) { vm.send(Command.VolumeStep(1)) }
            withTimeout(TIMEOUT_MS) { vm.ui.first { it.player?.volume == 6 } }
        } finally {
            withContext(uiThread) { vm.stop() }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
