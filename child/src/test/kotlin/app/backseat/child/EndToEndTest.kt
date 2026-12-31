package app.backseat.child

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeBattery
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
import app.backseat.protocol.Command
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.Reply
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.SystemCrypto
import app.backseat.remote.CodeNote
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.HostStore
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.NotPairedException
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.pairing.MemorySecretStore
import app.backseat.remote.pairing.PairingStore
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.Executors

/**
 * The real remote (`:remote`: its connector and view model) against the real server (`RemoteServer`)
 * over a loopback socket, both speaking version 3. `setUp` pairs a remote with the code the player
 * shows, as a parent would; most cases go on with that pairing.
 */
class EndToEndTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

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

    /** Where the player keeps its remotes: a restarted player reads them back from here. */
    private val playerStore = FakeStore()
    private var registry = RemoteRegistry(playerStore)
    private var desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
    private var server = newServer()
    private val port = freePort()
    private val connector = KtorConnector(CIO.create(), port)
    private val extraConnectors = mutableListOf<KtorConnector>()

    /** The remote paired in [setUp]. */
    private lateinit var pairing: Pairing

    /** The view model's scope is confined to one thread, as its contract says. */
    private val uiThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val uiScope = CoroutineScope(SupervisorJob() + uiThread)

    private fun newServer() = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, registry, desk)

    private val code: String get() = (desk.mode.value as PairingMode.Open).code

    @Before fun setUp() = runBlocking {
        server.start(port)
        desk.open()
        val outcome = withTimeout(TIMEOUT_MS) { connector.pair(HOST, code, "Test phone") }
        pairing = (outcome as PairOutcome.Paired).pairing
        // The player stored it: the remote's closing message reached it before the socket went.
        assertEquals(pairing.remoteId, registry.remotes.value.single().id)
    }

    @After fun tearDown() {
        server.stop()
        scope.cancel()
        uiScope.cancel()
        uiThread.close()
        connector.close()
        extraConnectors.forEach { it.close() }
    }

    private class MemoryHostStore : HostStore {
        override var lastHost: String? = null
    }

    private fun viewModel(pairings: PairingStore, name: String = "Test phone", store: HostStore = MemoryHostStore()) =
        RemoteViewModel(connector, Discovery(connector, hosts = listOf(HOST)), store, pairings, name, uiScope)

    private suspend fun RemoteViewModel.until(what: String, check: (RemoteUiState) -> Boolean): RemoteUiState =
        withTimeoutOrNull(TIMEOUT_MS) { ui.first(check) } ?: throw AssertionError("never $what; last ${ui.value}")

    private suspend fun RemoteViewModel.onUi(block: RemoteViewModel.() -> Unit) = withContext(uiThread) { block() }

    // --- The link, over the pairing made in setUp ---

    @Test fun volumeStepComesBackAsState() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val link = connector.open(HOST, pairing)
            coroutineScope {
                val volumes = Channel<Int>(Channel.UNLIMITED)
                val reader = launch {
                    link.messages.filterIsInstance<Reply.State>().collect { volumes.trySend(it.state.volume) }
                }
                assertEquals(5, volumes.receive()) // the first message is the full State
                link.send(Command.VolumeStep(1))
                while (volumes.receive() != 6) { /* states in between may repeat the old volume */ }
                reader.cancel()
            }
        }
    }

    @Test fun theBatteryReachesTheRemote() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val link = connector.open(HOST, pairing)
            coroutineScope {
                val states = Channel<Pair<Int?, Boolean>>(Channel.UNLIMITED)
                val reader = launch {
                    link.messages.filterIsInstance<Reply.State>().collect { states.trySend(it.state.batteryPercent to it.state.charging) }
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
            val info = checkNotNull(connector.ping(HOST, 1_000)) { "no answer to the ping" }
            assertEquals(PROTOCOL_VERSION, info.protocol)
            assertEquals(registry.playerId, info.player)
            assertFalse(info.pairing) // pairing mode closed when the remote was added
            val link = connector.open(HOST, pairing)
            coroutineScope {
                val reader = launch { link.messages.collect { } } // the answers come only while it is read
                assertNotNull(link.library())
                assertNull(link.thumb("nope"))
                reader.cancel()
            }
        }
    }

    @Test fun nothingListeningMeansNoPing() = runBlocking<Unit> {
        val closed = freePort()
        val dead = KtorConnector(CIO.create(), closed).also { extraConnectors += it }
        assertNull(dead.ping(HOST, 500))
        assertEquals(PairOutcome.Failed, dead.pair(HOST, "123456", "Test phone"))
    }

    @Test fun messagesCompleteWhenTheServerStopsAndSendOnTheDeadLinkDoesNothing() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val link = connector.open(HOST, pairing)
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
            val link = connector.open(HOST, pairing)
            val reader = launch(start = CoroutineStart.ATOMIC) { link.messages.collect { } }
            while (server.controlSockets == 0) delay(10)
            reader.cancelAndJoin()
            while (server.controlSockets != 0) delay(10)
        }
    }

    @Test fun anOpenThatIsCancelledLeavesNoSocketBehind() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            // Cancel at many moments of the upgrade and the handshake; whenever it finishes anyway, it is closed.
            repeat(40) { millis ->
                withTimeoutOrNull(millis.toLong()) {
                    connector.open(HOST, pairing).messages.collect { }
                }
            }
            delay(300)
            while (server.controlSockets != 0) delay(10)
        }
    }

    @Test fun viewModelConnectsAndShowsTheServersState() = runBlocking<Unit> {
        val store = MemoryHostStore()
        val vm = viewModel(PairingStore(MemorySecretStore()).apply { pairing = this@EndToEndTest.pairing }, store = store)
        vm.onUi { start() }
        try {
            val ui = vm.until("connected with the library") { it.status == ConnectionStatus.Connected && it.library != null }
            assertEquals(5, ui.player?.volume)
            assertEquals(HOST, store.lastHost)
            vm.onUi { send(Command.VolumeStep(1)) }
            vm.until("the new volume") { it.player?.volume == 6 }
        } finally {
            vm.onUi { stop() }
        }
    }

    // --- Pairing ---

    @Test fun pairingWithTheCodeOnThePlayerThenConnecting() = runBlocking<Unit> {
        val pairings = PairingStore(MemorySecretStore())
        val vm = viewModel(pairings, name = "Second phone")
        vm.onUi { start() }
        try {
            vm.until("asked to pair") { it.pairing == PairingHint.PairThisPhone }
            desk.open() // a parent taps "Add a remote" on the player
            vm.until("the code entry") { it.pairing == PairingHint.EnterCode }
            vm.onUi { submitCode(code) }
            val ui = vm.until("connected") { it.status == ConnectionStatus.Connected }
            assertEquals(5, ui.player?.volume)
            val made = checkNotNull(pairings.pairing) { "nothing stored" }
            assertEquals(registry.playerId, made.playerId)
            val added = registry.remotes.value.single { it.id == made.remoteId }
            assertEquals("Second phone", added.name)
            assertEquals(2, registry.remotes.value.size) // the one from setUp stays
            assertEquals(PairingMode.Closed, desk.mode.value)
        } finally {
            vm.onUi { stop() }
        }
    }

    @Test fun aWrongCodeGivesANewCodeOnThePlayer() = runBlocking<Unit> {
        val pairings = PairingStore(MemorySecretStore())
        val vm = viewModel(pairings)
        desk.open()
        val shown = code
        vm.onUi { start() }
        try {
            vm.until("the code entry") { it.pairing == PairingHint.EnterCode }
            vm.onUi { submitCode(wrong(shown)) }
            vm.until("no match") { it.codeNote == CodeNote.NoMatch && it.pairing == PairingHint.EnterCode }
            // The remote's failure message reaches the player a moment later: then it shows a new code.
            val now = withTimeoutOrNull(TIMEOUT_MS) { desk.mode.first { it is PairingMode.Open && it.code != shown } }
                as? PairingMode.Open ?: throw AssertionError("no new code: ${desk.mode.value}")
            assertTrue(now.lastFailed)
            assertNull(pairings.pairing)
            assertEquals(1, registry.remotes.value.size)
            // The new code pairs.
            vm.onUi { submitCode(now.code) }
            vm.until("connected") { it.status == ConnectionStatus.Connected }
            assertNotNull(pairings.pairing)
        } finally {
            vm.onUi { stop() }
        }
    }

    @Test fun anUnpairedRemoteGetsNoState() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val stranger = Pairing(registry.playerId, PairingWire.newId(), SystemCrypto.random(32))
            assertThrowsNotPaired { connector.open(HOST, stranger) }
            assertThrowsNotPaired { connector.camera(HOST, stranger).toList() }
            // A known id with the wrong key is no better: the session does not open, nothing comes.
            val forged = Pairing(registry.playerId, pairing.remoteId, SystemCrypto.random(32))
            val got = runCatching { connector.open(HOST, forged).messages.toList() }
            assertTrue("a forged key got ${got.getOrNull()}", got.getOrNull().isNullOrEmpty())
            // And none of these sockets is left on the player.
            withTimeoutOrNull(TIMEOUT_MS) { while (server.controlSockets != 0) delay(10) }
                ?: throw AssertionError("control sockets left: ${server.controlSockets}")
        }
    }

    @Test fun thePlayerRestartsAndTheRemoteReconnectsWithoutPairingAgain() = runBlocking<Unit> {
        val pairings = PairingStore(MemorySecretStore()).apply { pairing = this@EndToEndTest.pairing }
        val vm = viewModel(pairings)
        vm.onUi { start() }
        try {
            vm.until("connected") { it.status == ConnectionStatus.Connected }
            // The player app restarts: a new registry and server over what it stored.
            server.stop()
            vm.until("the link gone") { it.status != ConnectionStatus.Connected }
            registry = RemoteRegistry(playerStore)
            desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
            server = newServer()
            server.start(port)
            vm.until("connected again") { it.status == ConnectionStatus.Connected }
            assertSame(pairing, pairings.pairing)
            assertEquals(PairingMode.Closed, desk.mode.value) // nobody paired
            assertEquals(pairing.remoteId, registry.remotes.value.single().id)
        } finally {
            vm.onUi { stop() }
        }
    }

    @Test fun removingTheRemoteOnThePlayerEndsItsLinkAndItAsksToPair() = runBlocking<Unit> {
        val pairings = PairingStore(MemorySecretStore()).apply { pairing = this@EndToEndTest.pairing }
        val vm = viewModel(pairings)
        vm.onUi { start() }
        try {
            vm.until("connected") { it.status == ConnectionStatus.Connected }
            registry.remove(pairing.remoteId)
            val ui = vm.until("asked to pair") { it.pairing == PairingHint.PairThisPhone }
            assertNotEquals(ConnectionStatus.Connected, ui.status)
            assertSame(pairing, pairings.pairing) // kept: "not known" is not authenticated
            delay(QUIET_MS)
            assertNotEquals(ConnectionStatus.Connected, vm.ui.value.status)
        } finally {
            vm.onUi { stop() }
        }
    }

    @Test fun theCameraPictureArrivesOverThePairedSocket() = runBlocking<Unit> {
        withTimeout(TIMEOUT_MS) {
            val received = Channel<ByteArray>(Channel.UNLIMITED)
            val collector = scope.launch { connector.camera(HOST, pairing).collect { received.send(it) } }
            while (camera.frameCollectors == 0) delay(10)
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
            camera.emitFrame(jpeg)
            assertArrayEquals(jpeg, received.receive())
            collector.cancelAndJoin()
        }
    }

    private suspend fun assertThrowsNotPaired(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: NotPairedException) {
            return
        }
        throw AssertionError("no NotPairedException")
    }

    /** A code that differs from [code] in its first digit. */
    private fun wrong(code: String) = ((code[0] - '0' + 1) % 10).toString() + code.substring(1)

    private companion object {
        const val HOST = "127.0.0.1"
        const val TIMEOUT_MS = 10_000L
        const val QUIET_MS = 200L
    }
}
