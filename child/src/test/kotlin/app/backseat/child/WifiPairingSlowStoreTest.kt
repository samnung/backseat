package app.backseat.child

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.core.StateStore
import app.backseat.child.pairing.PairedRemote
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.child.server.RemoteServer
import app.backseat.child.server.freePort
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.HostStore
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.Transport
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.Link
import app.backseat.remote.net.NotPairedException
import app.backseat.remote.pairing.MemorySecretStore
import app.backseat.remote.pairing.PairingStore
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pairing over Wi-Fi with a player whose storage is slow to take a new remote (the Keystore wrap and a
 * synchronous write on a slow phone): the remote must not open its first link before the player has
 * kept it, or that link is refused as "not paired" and the parent is sent back to "Pair this phone".
 * The real server and the real remote (connector and view model) over a loopback socket.
 */
class WifiPairingSlowStoreTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    /** The player's store, taking [SLOW_MS] to write the list of remotes, as a slow disk would. */
    private class SlowRemotesStore(private val inner: FakeStore = FakeStore()) : StateStore by inner {
        override var remotes: List<PairedRemote>
            get() = inner.remotes
            set(value) {
                Thread.sleep(SLOW_MS) // the player's own thread, as the real write blocks it
                inner.remotes = value
            }
    }

    /** The real connector, counting the links the player refused as not paired. */
    private class Counting(private val real: KtorConnector) : Connector by real {
        val notPaired = AtomicInteger()

        override suspend fun open(host: String, pairing: Pairing): Link = try {
            real.open(host, pairing)
        } catch (e: NotPairedException) {
            notPaired.incrementAndGet()
            throw e
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val controller = CarController(FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), FakeStore(), FakeSource(), camera, scope)
    private val registry = RemoteRegistry(SlowRemotesStore())
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
    private val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, registry, desk)
    private val port = freePort()
    private val ktor = KtorConnector(CIO.create(), port)
    private val connector = Counting(ktor)

    private val ui = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val uiScope = CoroutineScope(SupervisorJob() + ui)
    private val pairings = PairingStore(MemorySecretStore())
    private val vm = RemoteViewModel(connector, Discovery(connector, hosts = listOf(HOST)), MemoryHostStore(), pairings, "Test phone", uiScope)

    @After fun tearDown() {
        runBlocking { withContext(ui) { vm.stop() } }
        server.stop()
        uiScope.cancel()
        scope.cancel()
        ui.close()
        ktor.close()
    }

    private suspend fun until(what: String, check: (RemoteUiState) -> Boolean): RemoteUiState =
        withTimeoutOrNull(WAIT_MS) { vm.ui.first(check) } ?: throw AssertionError("never $what; last ${vm.ui.value}")

    @Test fun theFirstConnectAfterTheCodeIsNotRefused() = runBlocking<Unit> {
        server.start(port)
        // Every state the remote shows, none skipped: Unconfined runs the collector as each one is set.
        val seen = CopyOnWriteArrayList<RemoteUiState>()
        scope.launch(Dispatchers.Unconfined) { vm.ui.collect { seen += it } }
        desk.open()
        withContext(ui) { vm.start() }
        until("the code entry") { it.pairing == PairingHint.EnterCode }
        val code = (desk.mode.value as PairingMode.Open).code
        val from = seen.size
        withContext(ui) { vm.submitCode(code) }
        val ui = until("connected") { it.status == ConnectionStatus.Connected }
        assertEquals(Transport.WiFi, ui.transport)
        assertEquals("the player answered not paired", 0, connector.notPaired.get())
        val after = seen.drop(from).takeWhile { it.status != ConnectionStatus.Connected }
        assertTrue("back to Pair this phone: $after", after.none { it.pairing == PairingHint.PairThisPhone })
        assertEquals(pairings.pairing!!.remoteId, registry.remotes.value.single().id)
    }

    private class MemoryHostStore : HostStore {
        override var lastHost: String? = null
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val SLOW_MS = 500L
        const val WAIT_MS = 30_000L
    }
}
