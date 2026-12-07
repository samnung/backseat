package app.carapp.child

import app.carapp.child.core.CarController
import app.carapp.child.core.FakeDevice
import app.carapp.child.core.FakeEngine
import app.carapp.child.core.FakeSource
import app.carapp.child.core.FakeStore
import app.carapp.child.server.RemoteServer
import app.carapp.protocol.Command
import app.carapp.protocol.ServerMessage
import app.carapp.remote.ConnectionStatus
import app.carapp.remote.HostStore
import app.carapp.remote.RemoteViewModel
import app.carapp.remote.net.Discovery
import app.carapp.remote.net.KtorConnector
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
    private val controller = CarController(
        engine = FakeEngine(),
        device = FakeDevice(volume = 5, volumeMax = 15),
        store = FakeStore(),
        source = FakeSource(),
        scope = scope,
    )
    private val server = RemoteServer(controller, thumb = { null })
    private val port = ServerSocket(0).use { it.localPort }
    private val connector = KtorConnector(CIO.create(), port)

    @Before fun setUp() = server.start(port)

    @After fun tearDown() {
        server.stop()
        scope.cancel()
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

    @Test fun pingAndLibraryAndMissingThumbnail() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            assertTrue(connector.ping("127.0.0.1", 1_000))
            assertNotNull(connector.library("127.0.0.1"))
            assertNull(connector.thumb("127.0.0.1", "nope"))
        }
    }

    @Test fun nothingListeningMeansNoPing() = runBlocking<Unit> {
        val closed = ServerSocket(0).use { it.localPort }
        assertFalse(KtorConnector(CIO.create(), closed).ping("127.0.0.1", 500))
    }

    @Test fun viewModelConnectsAndShowsTheServersState() = runBlocking<Unit> {
        val store = object : HostStore { override var lastHost: String? = null }
        val vm = RemoteViewModel(connector, Discovery(connector, hosts = listOf("127.0.0.1")), store, scope)
        vm.start()
        try {
            val ui = withTimeout(TIMEOUT_MS) { vm.ui.first { it.status == ConnectionStatus.Connected && it.library != null } }
            assertEquals(5, ui.player?.volume)
            assertEquals("127.0.0.1", store.lastHost)
            vm.send(Command.VolumeStep(1))
            withTimeout(TIMEOUT_MS) { vm.ui.first { it.player?.volume == 6 } }
        } finally {
            vm.stop()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
