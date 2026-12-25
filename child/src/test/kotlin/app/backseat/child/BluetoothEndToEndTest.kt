package app.backseat.child

import app.backseat.child.ble.BleEvent
import app.backseat.child.ble.BleLink
import app.backseat.child.ble.FakeBlePort
import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.core.video
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.child.server.pairByHand
import app.backseat.protocol.Command
import app.backseat.protocol.PingInfo
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.SystemCrypto
import app.backseat.remote.CodeNote
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.HostStore
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.Transport
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.Link
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.pairing.MemorySecretStore
import app.backseat.remote.pairing.PairingStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real remote (`:remote`: its view model, Bluetooth finder and secure link) against the player's real
 * Bluetooth link (`BleLink`, with its registry and pairing desk), joined by [BridgeCentral] over the
 * player's fake GATT server. No Wi-Fi: the remote has only Bluetooth. Every case runs with 20-byte
 * fragments (the smallest a phone can have) and with 180-byte ones (a usual negotiated size), on virtual
 * time: every wait is bounded by it, nothing sleeps.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothEndToEndTest {

    private inner class Rig(val scope: TestScope, fragment: Int) {
        val port = FakeBlePort()
        private val store = FakeStore()
        val registry = RemoteRegistry(store)
        val controller = CarController(
            FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), store, FakeSource(listOf(video("a"), video("b"))), FakeCamera(),
            scope.backgroundScope,
        )
        val desk = PairingDesk(registry, scope.backgroundScope, clock = { scope.testScheduler.currentTime })
        private val link = BleLink(port, controller, registry, desk, scope.backgroundScope)
        val central = BridgeCentral(port, fragment)
        val pairings = PairingStore(MemorySecretStore())
        val vm = RemoteViewModel(
            NoWifi, Discovery(NoWifi, hosts = emptyList()), MemoryHostStore(), pairings, "Test phone", scope.backgroundScope,
            bluetooth = BluetoothFinder(central, pairings, "Test phone"),
        )

        val code: String get() = (desk.mode.value as PairingMode.Open).code

        suspend fun start(): Rig = apply {
            controller.refreshLibrary()
            link.start()
            scope.runCurrent()
        }

        /** This remote paired on the player by hand, as if a code had been entered earlier. */
        fun paired(): Pairing = registry.pairByHand("Test phone").also { pairings.pairing = it }

        suspend fun until(what: String, check: (RemoteUiState) -> Boolean): RemoteUiState =
            withTimeoutOrNull(TIMEOUT_MS) { vm.ui.first(check) } ?: throw AssertionError("never $what; last ${vm.ui.value}")

        /** The remote stops, which ends its connection; the player's link goes with the test's scope. */
        fun stop() {
            vm.stop()
            scope.runCurrent()
        }
    }

    private suspend fun TestScope.each(block: suspend (Rig) -> Unit) {
        for (fragment in FRAGMENTS) {
            val rig = Rig(this, fragment).start()
            try {
                block(rig)
            } catch (e: Throwable) {
                throw AssertionError("with $fragment-byte fragments: ${e.message}", e)
            } finally {
                rig.stop()
            }
            assertFalse("two GATT operations at once", rig.central.overlapped)
        }
    }

    @Test fun pairingWithTheCodeThenStateArrives() = runTest {
        each { r ->
            r.vm.start()
            r.until("asked to pair") { it.pairing == PairingHint.PairThisPhone }
            r.desk.open() // a parent taps "Add a remote" on the player
            r.until("the code entry") { it.pairing == PairingHint.EnterCode }
            r.vm.submitCode(r.code)
            val ui = r.until("connected") { it.status == ConnectionStatus.Connected }
            assertEquals(Transport.Bluetooth, ui.transport)
            assertEquals(5, ui.player?.volume)
            val made = checkNotNull(r.pairings.pairing) { "nothing stored" }
            assertEquals(r.registry.playerId, made.playerId)
            val added = r.registry.remotes.value.single()
            assertEquals(made.remoteId, added.id)
            assertEquals("Test phone", added.name)
            assertEquals(PairingMode.Closed, r.desk.mode.value)
            assertEquals(1, r.central.connections.size) // paired, then a session, on the one connection
        }
    }

    @Test fun aWrongCodeThenTheRightOne() = runTest {
        each { r ->
            r.desk.open()
            val shown = r.code
            r.vm.start()
            r.until("the code entry") { it.pairing == PairingHint.EnterCode }
            r.vm.submitCode(wrong(shown))
            r.until("no match") { it.codeNote != null && it.pairing == PairingHint.EnterCode }
            // The player shows a new code once the remote's failure message reached it.
            val now = withTimeoutOrNull(TIMEOUT_MS) { r.desk.mode.first { it is PairingMode.Open && it.code != shown } }
                as? PairingMode.Open ?: throw AssertionError("no new code: ${r.desk.mode.value}")
            r.vm.submitCode(now.code)
            r.until("connected") { it.status == ConnectionStatus.Connected }
            assertEquals(1, r.registry.remotes.value.size)
        }
    }

    @Test fun aCommandFromTheRemoteReachesTheController() = runTest {
        each { r ->
            r.paired()
            r.vm.start()
            r.until("connected") { it.status == ConnectionStatus.Connected }
            r.vm.send(Command.VolumeStep(1))
            r.until("the new volume") { it.player?.volume == 6 }
            assertEquals(6, r.controller.state.value.volume)
            r.vm.send(Command.PlayVideo("b"))
            r.until("the video playing") { it.player?.videoId == "b" }
            assertEquals("b", r.controller.state.value.videoId)
        }
    }

    @Test fun theLibraryArrivesOverBluetooth() = runTest {
        each { r ->
            r.paired()
            r.vm.start()
            val ui = r.until("the library") { it.status == ConnectionStatus.Connected && it.library != null }
            assertEquals(Transport.Bluetooth, ui.transport)
            assertEquals(r.controller.library(), ui.library)
            assertEquals(listOf("a", "b"), ui.library!!.sections.flatMap { s -> s.videos.map { it.id } })
        }
    }

    @Test fun afterForgetAllTheRemoteIsOfferedToPairAgain() = runTest {
        each { r ->
            val old = r.paired()
            r.vm.start()
            r.until("connected") { it.status == ConnectionStatus.Connected }
            r.registry.removeAll() // a parent taps "Forget all remotes" on the player
            val ui = r.until("asked to pair") { it.pairing == PairingHint.PairThisPhone }
            assertNotEquals(ConnectionStatus.Connected, ui.status)
            assertSame(old, r.pairings.pairing) // kept: "not known" is not authenticated
            // And pairing again works, on the connection that was refused.
            val connections = r.central.connections.size
            r.desk.open()
            r.until("the code entry") { it.pairing == PairingHint.EnterCode }
            r.vm.submitCode(r.code)
            r.until("connected again") { it.status == ConnectionStatus.Connected }
            assertNotSame(old, r.pairings.pairing)
            assertEquals(r.pairings.pairing!!.remoteId, r.registry.remotes.value.single().id)
            assertEquals(connections, r.central.connections.size)
        }
    }

    @Test fun aRemoteThePlayerDoesNotKnowStaysConnectedAndOffered() = runTest {
        each { r ->
            r.pairings.pairing = Pairing(r.registry.playerId, PairingWire.newId(), SystemCrypto.random(32))
            r.vm.start()
            r.until("asked to pair") { it.pairing == PairingHint.PairThisPhone }
            val since = testScheduler.currentTime
            withTimeoutOrNull(70_000) { r.vm.ui.first { it.pairing != PairingHint.PairThisPhone } }
                ?.let { throw AssertionError("the offer went at ${testScheduler.currentTime - since} ms: $it") }
            assertTrue("the player disconnected it: ${r.port.disconnects}", r.port.disconnects.isEmpty())
            assertEquals(1, r.central.connections.size)
            // And the code still pairs on that connection.
            r.desk.open()
            r.until("the code entry") { it.pairing == PairingHint.EnterCode }
            r.vm.submitCode(r.code)
            r.until("connected") { it.status == ConnectionStatus.Connected }
            assertEquals(1, r.central.connections.size)
        }
    }

    @Test fun aRemoteThePlayerPushedOutComesBackByItselfAndPairs() = runTest {
        each { r ->
            // The player's disconnect does not end the connection on this phone (see AndroidBlePort).
            r.central.keepsDroppedConnections = true
            r.desk.open()
            r.vm.start()
            r.until("the code entry") { it.pairing == PairingHint.EnterCode }
            // Four strangers connect: the remote, the oldest phone without a session, is pushed out.
            (1..4).forEach { r.port.emit(BleEvent.Connected("CC:CC:CC:CC:CC:0$it")) }
            runCurrent()
            assertEquals(listOf(BridgeCentral.PHONE), r.port.disconnects)
            assertEquals(1, r.central.connections.size)
            val shown = r.code
            // Its first try is refused at once and ends that connection; the code is not spent.
            r.vm.submitCode(shown)
            r.until("did not finish") { it.codeNote == CodeNote.NotFinished }
            r.until("the code entry on a new connection") { it.pairing == PairingHint.EnterCode && r.central.connections.size == 2 }
            assertEquals(shown, r.code)
            r.vm.submitCode(shown)
            r.until("connected") { it.status == ConnectionStatus.Connected }
            assertEquals(r.pairings.pairing!!.remoteId, r.registry.remotes.value.single().id)
        }
    }

    private class MemoryHostStore : HostStore {
        override var lastHost: String? = null
    }

    /** No Wi-Fi at all: nothing answers. */
    private object NoWifi : Connector {
        override suspend fun ping(host: String, timeoutMs: Long): PingInfo? {
            delay(timeoutMs)
            return null
        }

        override suspend fun pair(host: String, code: String, name: String, keep: (Pairing) -> Unit): PairOutcome = PairOutcome.Failed

        override suspend fun open(host: String, pairing: Pairing): Link = throw IllegalStateException("no Wi-Fi")

        override fun camera(host: String, pairing: Pairing): Flow<ByteArray> = emptyFlow()

        override fun audio(host: String, pairing: Pairing): Flow<ByteArray> = emptyFlow()
    }

    /** A code that differs from [code] in its first digit. */
    private fun wrong(code: String) = ((code[0] - '0' + 1) % 10).toString() + code.substring(1)

    private companion object {
        val FRAGMENTS = listOf(20, 180)
        const val TIMEOUT_MS = 60_000L
    }
}
