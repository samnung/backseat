package app.backseat.child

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
import app.backseat.child.server.RemoteServer
import app.backseat.child.server.TestRemote
import app.backseat.child.server.freePort
import app.backseat.child.server.nextBinary
import app.backseat.child.server.pairByHand
import app.backseat.child.server.sendBinary
import app.backseat.protocol.Paths
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.RemotePairing
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.HostStore
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.Transport
import app.backseat.remote.ble.BlePipe
import app.backseat.remote.ble.BleRadio
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.pairing.MemorySecretStore
import app.backseat.remote.pairing.PairingStore
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.websocket.close
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import io.ktor.client.engine.cio.CIO as ClientCIO

/**
 * Both real links of the player on one [RemoteRegistry] and one [PairingDesk], as in the app: the real
 * server (`RemoteServer`, over a loopback socket) and the real Bluetooth link (`BleLink`, through
 * [BridgeCentral] over the player's fake GATT server). The remote is the real one too: its view model
 * with its connector and its Bluetooth finder. One pairing, made over either link, must serve both.
 *
 * Real time, as for sockets. The view model, the Bluetooth link, its fake port and the bridge all run on
 * one thread ([ui]), so the bridge and the port, which are not thread-safe, are only touched there.
 * Every wait is bounded; nothing waits for a fixed time to pass, except to see that something does not
 * happen.
 */
class BothLinksEndToEndTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(90)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ui = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val uiScope = CoroutineScope(SupervisorJob() + ui)

    private val camera = FakeCamera()
    private val controller = CarController(
        FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), FakeStore(), FakeSource(listOf(video("a"))), camera, scope,
    )
    private val registry = RemoteRegistry(FakeStore())
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })

    // The player's two links.
    private val port = freePort()
    private val server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, registry, desk)
    private val blePort = FakeBlePort()
    private val bleLog = CopyOnWriteArrayList<String>()
    private val bleLink = BleLink(blePort, controller, registry, desk, uiScope, log = { bleLog += it })

    // The remote.
    private val connector = KtorConnector(ClientCIO.create(), port)
    private val central = BridgeCentral(blePort, FRAGMENT)
    private val pairings = PairingStore(MemorySecretStore())
    private val vm = RemoteViewModel(
        connector, Discovery(connector, hosts = listOf(HOST)), MemoryHostStore(), pairings, "Test phone", uiScope,
        bluetooth = BluetoothFinder(central, pairings, "Test phone"),
    )
    private val client = HttpClient(ClientCIO) { install(WebSockets) }

    private val code: String get() = (desk.mode.value as PairingMode.Open).code

    private suspend fun onUi(block: suspend () -> Unit) = withContext(ui) { block() }

    private suspend fun start(wifi: Boolean, bluetooth: Boolean) {
        controller.refreshLibrary()
        if (wifi) server.start(port)
        onUi {
            central.radio.value = if (bluetooth) BleRadio.On else BleRadio.Off
            bleLink.start()
        }
    }

    @After fun tearDown() {
        runBlocking { onUi { vm.stop() } }
        server.stop()
        bleLink.stop()
        uiScope.cancel()
        scope.cancel()
        ui.close()
        connector.close()
        client.close()
    }

    private suspend fun until(what: String, check: (RemoteUiState) -> Boolean): RemoteUiState =
        withTimeoutOrNull(WAIT_MS) { vm.ui.first(check) } ?: throw AssertionError("never $what; last ${vm.ui.value}")

    /** Waits until [check] holds, looking every few milliseconds. */
    private suspend fun untilTrue(what: String, check: suspend () -> Boolean) {
        withTimeoutOrNull(WAIT_MS) { while (!check()) delay(10) } ?: throw AssertionError("never $what")
    }

    /** A Bluetooth session of [remoteId] began on the player. */
    private fun bleSessionsOf(remoteId: String) = bleLog.count { it.endsWith("is remote $remoteId") }

    @Test fun pairedOverWifiThenWithoutWifiBluetoothComesUpWithoutACode() = runBlocking<Unit> {
        start(wifi = true, bluetooth = false) // the code is sure to go over Wi-Fi
        desk.open()
        onUi { vm.start() }
        until("the code entry") { it.pairing == PairingHint.EnterCode }
        onUi { vm.submitCode(code) }
        until("connected over Wi-Fi") { it.status == ConnectionStatus.Connected && it.transport == Transport.WiFi }
        val made = checkNotNull(pairings.pairing) { "nothing stored" }
        assertEquals(made.remoteId, registry.remotes.value.single().id)
        assertEquals(PairingMode.Closed, desk.mode.value)

        // The car leaves the hotspot: no Wi-Fi. Bluetooth comes up with the same pairing.
        server.stop()
        onUi { central.radio.value = BleRadio.On }
        until("connected over Bluetooth") { it.status == ConnectionStatus.Connected && it.transport == Transport.Bluetooth }
        assertSame(made, pairings.pairing)
        assertEquals(1, bleSessionsOf(made.remoteId))
        assertEquals(PairingMode.Closed, desk.mode.value) // no code was shown or asked for
        assertEquals(1, registry.remotes.value.size)
    }

    @Test fun pairedOverBluetoothThenWifiOpensWithoutACode() = runBlocking<Unit> {
        start(wifi = false, bluetooth = true) // no server yet: the code is sure to go over Bluetooth
        desk.open()
        onUi { vm.start() }
        until("the code entry") { it.pairing == PairingHint.EnterCode }
        onUi { vm.submitCode(code) }
        until("connected over Bluetooth") { it.status == ConnectionStatus.Connected && it.transport == Transport.Bluetooth }
        val made = checkNotNull(pairings.pairing) { "nothing stored" }
        assertEquals(made.remoteId, registry.remotes.value.single().id)

        // The hotspot comes up: Wi-Fi opens with the same pairing and takes over.
        server.start(port)
        until("connected over Wi-Fi") { it.status == ConnectionStatus.Connected && it.transport == Transport.WiFi }
        assertSame(made, pairings.pairing)
        assertEquals(PairingMode.Closed, desk.mode.value)
        assertEquals(1, registry.remotes.value.size)
        assertTrue("no control socket on the player", server.controlSockets > 0)
    }

    @Test fun removingTheRemoteOnThePlayerCutsBothLinks() = runBlocking<Unit> {
        val pairing = registry.pairByHand("Test phone").also { pairings.pairing = it }
        start(wifi = true, bluetooth = true)
        onUi { vm.start() }
        until("connected over Wi-Fi") { it.status == ConnectionStatus.Connected && it.transport == Transport.WiFi }
        untilTrue("a Bluetooth session beside it") { bleSessionsOf(pairing.remoteId) == 1 }
        untilTrue("a control socket") { server.controlSockets > 0 }

        registry.remove(pairing.remoteId) // a parent taps Remove on the player
        untilTrue("the control socket closed") { server.controlSockets == 0 }
        untilTrue("the Bluetooth phone disconnected") { BridgeCentral.PHONE in onUiValue { blePort.disconnects.toList() } }
        val ui = until("asked to pair") { it.pairing == PairingHint.PairThisPhone }
        assertNotEquals(ConnectionStatus.Connected, ui.status)
        // And neither link lets it back in.
        delay(QUIET_MS)
        assertNotEquals(ConnectionStatus.Connected, vm.ui.value.status)
        assertEquals(1, bleSessionsOf(pairing.remoteId))
        assertEquals(0, server.controlSockets)
    }

    @Test fun anExchangeOverWifiMakesBluetoothAnswerBusyAndStillFinishes() = runBlocking<Unit> {
        start(wifi = true, bluetooth = true)
        desk.open()
        val shown = code
        val wifi = TestRemote(client, "ws://$HOST:$port").socket(Paths.PAIR)
        val remote = RemotePairing(shown, "Wi-Fi phone")
        wifi.sendBinary(remote.start())
        var step = remote.receive(checkNotNull(wifi.nextBinary()) { "no PlayerKey" }) // under way on the desk now

        // Bluetooth, meanwhile: a RemoteKey is answered Busy.
        assertArrayEquals(PairingWire.failed(PairingFailure.Busy), bluetoothAnswerToRemoteKey(shown))

        // The Wi-Fi exchange goes on to its end.
        while (step is RemotePairing.Step.Send) {
            step.messages.forEach { wifi.sendBinary(it) }
            step = remote.receive(checkNotNull(wifi.nextBinary()) { "the player closed mid-exchange" })
        }
        val paired = step as? RemotePairing.Step.Paired ?: throw AssertionError("did not pair: $step")
        paired.messages.forEach { wifi.sendBinary(it) }
        untilTrue("the remote kept") { registry.remotes.value.any { it.id == paired.pairing.remoteId } }
        wifi.close()
    }

    @Test fun anExchangeOverBluetoothMakesWifiAnswerBusyAndStillFinishes() = runBlocking<Unit> {
        start(wifi = true, bluetooth = true)
        desk.open()
        val shown = code
        val remote = RemotePairing(shown, "Bluetooth phone")
        val pipe = onUiValue {
            val connection = central.connect(BridgeCentral.PLAYER)
            connection.subscribe()
            BlePipe(connection)
        }
        var step = onUiValue {
            check(pipe.send(remote.start())) { "RemoteKey not sent" }
            remote.receive(withTimeout(WAIT_MS) { pipe.incoming.receive() }) // under way on the desk now
        }

        // Wi-Fi, meanwhile: a pairing socket is answered Busy as it opens, and closed (so nothing is sent
        // on it: a send could meet the socket already closed).
        val wifi = TestRemote(client, "ws://$HOST:$port").socket(Paths.PAIR)
        assertArrayEquals(PairingWire.failed(PairingFailure.Busy), wifi.nextBinary())
        assertEquals(null, wifi.nextBinary())

        // The Bluetooth exchange goes on to its end.
        step = onUiValue {
            var now = step
            while (now is RemotePairing.Step.Send) {
                now.messages.forEach { check(pipe.send(it)) { "not sent" } }
                now = remote.receive(withTimeout(WAIT_MS) { pipe.incoming.receive() })
            }
            now
        }
        val paired = step as? RemotePairing.Step.Paired ?: throw AssertionError("did not pair: $step")
        onUiValue { paired.messages.forEach { check(pipe.send(it)) { "closing not sent" } } }
        untilTrue("the remote kept") { registry.remotes.value.any { it.id == paired.pairing.remoteId } }
        onUi { pipe.close() }
    }

    /** What the player answers over Bluetooth to a RemoteKey with [code], on a connection of its own. */
    private suspend fun bluetoothAnswerToRemoteKey(code: String): ByteArray = onUiValue {
        val connection = central.connect(BridgeCentral.PLAYER)
        connection.subscribe()
        val pipe = BlePipe(connection)
        try {
            check(pipe.send(RemotePairing(code, "Bluetooth phone").start())) { "RemoteKey not sent" }
            withTimeout(WAIT_MS) { pipe.incoming.receive() }
        } finally {
            pipe.close()
        }
    }

    private suspend fun <T> onUiValue(block: suspend () -> T): T = withContext(ui) { block() }

    private class MemoryHostStore : HostStore {
        override var lastHost: String? = null
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val FRAGMENT = 180
        const val WAIT_MS = 30_000L
        const val QUIET_MS = 1_000L
    }
}
