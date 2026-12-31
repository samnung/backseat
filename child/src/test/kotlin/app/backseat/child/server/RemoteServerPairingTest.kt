package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.Paths
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.RemotePairing
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** `/v3/pair`: the pairing exchange between the remote's machine and the player's desk. */
class RemoteServerPairingTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val store = FakeStore()
    private val controller = CarController(FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), store, FakeSource(), camera, scope)
    private val registry = RemoteRegistry(store)

    @After fun tearDown() = scope.cancel()

    private fun desk(idle: Duration = 5.seconds) =
        PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 }, idle = idle)

    private fun run(desk: PairingDesk, block: suspend ApplicationTestBuilder.(TestRemote) -> Unit) = testApplication {
        val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, registry, desk)
        application { with(server) { routes() } }
        block(TestRemote(createClient { install(WebSockets) }))
    }

    private val PairingDesk.code: String get() = (mode.value as PairingMode.Open).code

    /** A code that differs from [code] in its first digit. */
    private fun wrong(code: String) = ((code[0] - '0' + 1) % 10).toString() + code.substring(1)

    @Test fun pairingIsRefusedWhileClosed() {
        val desk = desk()
        run(desk) { remote ->
            val socket = remote.socket(Paths.PAIR)
            assertArrayEquals(PairingWire.failed(PairingFailure.Closed), socket.nextBinary())
            assertEquals(2, PairingFailure.Closed.reason)
            socket.awaitClosed()
            assertTrue(registry.remotes.value.isEmpty())
        }
    }

    @Test fun theRightCodePairsAndTheRemoteThenConnects() {
        val desk = desk().apply { open() }
        run(desk) { remote ->
            val step = remote.pair(desk.code, name = "Phone") as RemotePairing.Step.Paired
            assertEquals(registry.playerId, step.pairing.playerId)
            val added = registry.remotes.value.single()
            assertEquals(step.pairing.remoteId, added.id)
            assertEquals("Phone", added.name)
            assertEquals(PairingMode.Closed, desk.mode.value)
            assertEquals(5, remote.control(step.pairing).nextState().volume)
        }
    }

    @Test fun aWrongCodeFailsAndTheDeskShowsANewCode() {
        val desk = desk().apply { open() }
        run(desk) { remote ->
            val code = desk.code
            val step = remote.pair(wrong(code)) as RemotePairing.Step.Failed
            assertEquals(PairingFailure.NoMatch, step.reason)
            val now = desk.mode.value as PairingMode.Open
            assertNotEquals(code, now.code)
            assertTrue(now.lastFailed)
            assertTrue(registry.remotes.value.isEmpty())
        }
    }

    @Test fun aSecondPairingSocketIsRefusedWhileOneRuns() {
        val desk = desk().apply { open() }
        run(desk) { remote ->
            val code = desk.code
            val first = remote.socket(Paths.PAIR)
            first.sendBinary(RemotePairing(code, "A").start())
            checkNotNull(first.nextBinary()) // PlayerKey: the first exchange runs
            val second = remote.socket(Paths.PAIR)
            assertArrayEquals(PairingWire.failed(PairingFailure.Busy), second.nextBinary())
            assertEquals(3, PairingFailure.Busy.reason)
            second.awaitClosed()
            // The first is left alone, and the code is not spent.
            assertTrue(first.staysQuiet())
            assertEquals(code, desk.code)
        }
    }

    @Test fun aPairingSocketThatGoesSilentIsClosed() {
        val desk = desk(idle = 300.milliseconds).apply { open() }
        run(desk) { remote ->
            val socket = remote.socket(Paths.PAIR)
            socket.sendBinary(RemotePairing(desk.code, "A").start())
            checkNotNull(socket.nextBinary())
            // Then nothing: the desk ends the exchange, and the socket goes with it.
            socket.awaitClosed(within = 2.seconds)
            assertNotNull("the desk takes the next one", desk.begin())
        }
    }

    @Test fun closingPairingModeEndsARunningExchange() {
        val desk = desk().apply { open() }
        run(desk) { remote ->
            val socket = remote.socket(Paths.PAIR)
            socket.sendBinary(RemotePairing(desk.code, "A").start())
            checkNotNull(socket.nextBinary())
            desk.close()
            socket.awaitClosed(within = 2.seconds)
        }
    }
}
