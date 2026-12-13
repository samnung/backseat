package app.backseat.remote

import app.backseat.protocol.BleInfo
import app.backseat.protocol.BleReply
import app.backseat.protocol.BleRequest
import app.backseat.protocol.Command
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.remote.ble.BleFailure
import app.backseat.remote.ble.BleRadio
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.ble.FakeBleCentral
import app.backseat.remote.ble.FakeBleConnection
import app.backseat.remote.ble.FakePlayer
import app.backseat.remote.net.Discovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val ANDROID = "172.20.10.5"
private const val PLAYER = "player-1"

class RemoteViewModelBluetoothTest {

    private class Harness(
        private val scope: TestScope,
        wifi: Boolean,
        paired: Boolean,
        pairing: Boolean,
        inReach: Boolean,
    ) {
        val connector = FakeConnector().apply {
            answering = if (wifi) setOf(ANDROID) else emptySet()
            clock = { scope.currentTime }
        }
        val store = FakeHostStore(pairedPlayer = if (paired) PLAYER else null)
        val central = FakeBleCentral()
        val player = central.add(FakePlayer(PLAYER).apply { info = BleInfo(pairing = pairing, player = "00112233445566ff") }, inReach)
        // Wi-Fi's pairing, with the player the fake connector reports; Bluetooth keeps its own until Task 12.
        val pairings = pairingStore(pairingWith(PLAYER_ID))
        val vm = RemoteViewModel(
            connector, Discovery(connector), store, pairings, "Test", scope.backgroundScope,
            bluetooth = BluetoothFinder(central, store),
        )
        val ui get() = vm.ui.value
        val ble: FakeBleConnection get() = central.connection
        val wifiLink get() = connector.links.last()

        /** Starts, with the Bluetooth link subscribed (Wi-Fi, if any, opened too) and nothing reported yet. */
        fun start() {
            vm.start()
            scope.advanceTimeBy(100)
        }

        fun bleState(state: PlayerState) {
            ble.state(state)
            scope.runCurrent()
        }

        fun wifiState(state: PlayerState) {
            wifiLink.push(state)
            scope.runCurrent()
        }
    }

    private fun TestScope.harness(wifi: Boolean = false, paired: Boolean = true, pairing: Boolean = false, inReach: Boolean = true) =
        Harness(this, wifi, paired, pairing, inReach)

    @Test fun theCentralIsCreatedWhenTheViewModelFirstStarts() = runTest {
        val h = harness()
        runCurrent()
        assertEquals(0, h.central.starts)
        h.vm.start()
        runCurrent()
        assertEquals(1, h.central.starts)
    }

    @Test fun bluetoothAloneConnectsOnItsFirstState() = runTest {
        val h = harness()
        h.start()
        assertTrue(h.ble.subscribed)
        assertEquals(ConnectionStatus.Searching, h.ui.status) // subscribed, but nothing reported yet
        h.bleState(PlayerState(volume = 4))
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(Transport.Bluetooth, h.ui.transport)
        assertEquals(4, h.ui.player?.volume)
        assertNull(h.vm.host) // no thumbnails, no camera
        assertNull(h.ui.pairing)
    }

    @Test fun commandsGoOverBluetoothAndChangeNothingByThemselves() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(locked = false))
        h.vm.send(Command.SetLock(true))
        h.vm.send(Command.VolumeStep(1))
        advanceTimeBy(1_000)
        assertEquals(listOf(BleRequest.Cmd(Command.SetLock(true)), BleRequest.Cmd(Command.VolumeStep(1))), h.ble.requests.filterIsInstance<BleRequest.Cmd>())
        assertFalse(h.ui.player!!.locked)
        h.bleState(PlayerState(locked = true))
        assertTrue(h.ui.player!!.locked)
    }

    @Test fun wiFiWinsWhenBothAnswer() = runTest {
        val h = harness(wifi = true)
        h.start()
        h.wifiState(PlayerState(volume = 1))
        h.bleState(PlayerState(volume = 9))
        assertEquals(Transport.WiFi, h.ui.transport)
        assertEquals(1, h.ui.player?.volume) // what Wi-Fi reported, never Bluetooth's
        assertEquals(ANDROID, h.vm.host)
        h.vm.send(Command.Play)
        advanceTimeBy(1_000)
        assertEquals(listOf<Command>(Command.Play), h.wifiLink.sent)
        assertTrue(h.ble.requests.none { it is BleRequest.Cmd })
    }

    @Test fun bluetoothFirstThenWiFiTakesOverWhenItIsFound() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(volume = 9))
        assertEquals(Transport.Bluetooth, h.ui.transport)
        h.connector.answering = setOf(ANDROID) // the phones join the same Wi-Fi
        advanceTimeBy(3_000) // the next Wi-Fi attempt (at 2.5 s) finds it
        runCurrent()
        assertEquals(1, h.connector.links.size)
        assertEquals(Transport.Bluetooth, h.ui.transport) // until Wi-Fi reports
        h.wifiState(PlayerState(volume = 2))
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(Transport.WiFi, h.ui.transport)
        assertEquals(2, h.ui.player?.volume)
        assertEquals(ANDROID, h.vm.host)
        h.bleState(PlayerState(volume = 9))
        assertEquals(2, h.ui.player?.volume)
        h.vm.send(Command.Next)
        advanceTimeBy(100)
        assertEquals(listOf<Command>(Command.Next), h.wifiLink.sent)
        assertTrue(h.ble.requests.none { it is BleRequest.Cmd })
    }

    @Test fun whenWiFiDropsBluetoothIsUsedAtOnceWithItsOwnState() = runTest {
        val h = harness(wifi = true)
        h.start()
        h.wifiState(PlayerState(volume = 1))
        h.bleState(PlayerState(volume = 5))
        val statuses = mutableListOf<ConnectionStatus>()
        backgroundScope.launchCollect(h.vm) { statuses += it.status }
        runCurrent()
        h.connector.answering = emptySet()
        h.wifiLink.close()
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(Transport.Bluetooth, h.ui.transport)
        assertEquals(5, h.ui.player?.volume) // what Bluetooth last reported, not Wi-Fi's 1
        assertNull(h.vm.host)
        assertTrue(statuses.all { it == ConnectionStatus.Connected }, "$statuses")
        h.vm.send(Command.Pause)
        advanceTimeBy(1_000)
        assertEquals(listOf(BleRequest.Cmd(Command.Pause)), h.ble.requests.filterIsInstance<BleRequest.Cmd>())
        assertTrue(h.wifiLink.sent.isEmpty())
    }

    @Test fun aCommandSentOverOneLinkIsNeverSentOverTheOther() = runTest {
        val h = harness(wifi = true)
        h.start()
        h.wifiState(PlayerState())
        h.bleState(PlayerState())
        h.vm.send(Command.TogglePlay)
        runCurrent()
        h.connector.answering = emptySet()
        h.wifiLink.close()
        advanceTimeBy(30_000)
        h.bleState(PlayerState())
        assertEquals(listOf<Command>(Command.TogglePlay), h.wifiLink.sent)
        assertTrue(h.ble.requests.none { it is BleRequest.Cmd })
    }

    @Test fun whenBluetoothDropsTooItIsSearchingAsBefore() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState())
        h.ble.drop()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.ui.player)
        advanceTimeBy(1_200) // Bluetooth tries again a second later
        assertEquals(2, h.central.connections.size)
        h.bleState(PlayerState(volume = 3))
        assertEquals(ConnectionStatus.Connected, h.ui.status)
    }

    @Test fun aSilentBluetoothLinkIsDroppedAfterSixSeconds() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState())
        advanceTimeBy(5_900)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        advanceTimeBy(200)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertTrue(h.central.connections.first().disconnected)
    }

    @Test fun fragmentsOfALongReplyKeepTheBluetoothLinkAlive() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState())
        repeat(20) {
            advanceTimeBy(1_000)
            h.ble.fragments(byteArrayOf(it.toByte(), 1, 2, 3)) // a long library on its way, no State meanwhile
        }
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertFalse(h.ble.disconnected)
    }

    @Test fun theLibraryComesOverBluetoothWhenTheRevisionChanges() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(libraryRevision = 1))
        advanceTimeBy(500)
        assertEquals(listOf<BleRequest>(BleRequest.GetLibrary), h.ble.requests)
        h.ble.reply(BleReply.Library(library(1)))
        runCurrent()
        assertEquals(library(1), h.ui.library)
        repeat(3) { h.bleState(PlayerState(libraryRevision = 1)) }
        advanceTimeBy(500)
        assertEquals(1, h.ble.requests.size)
        h.bleState(PlayerState(libraryRevision = 2))
        advanceTimeBy(500)
        assertEquals(listOf<BleRequest>(BleRequest.GetLibrary, BleRequest.GetLibrary), h.ble.requests)
        assertEquals(0, h.connector.libraryCalls)
    }

    @Test fun aLibraryTooLargeForBluetoothIsAskedForAgainLater() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(libraryRevision = 1))
        advanceTimeBy(500)
        h.ble.reply(BleReply.Error(BleReply.Error.TOO_LARGE))
        runCurrent()
        assertNull(h.ui.library)
        h.bleState(PlayerState(libraryRevision = 1))
        advanceTimeBy(1_500) // the usual retry, a second later
        assertEquals(2, h.ble.requests.size)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
    }

    @Test fun movingToBluetoothDoesNotFetchTheSameLibraryAgain() = runTest {
        val h = harness(wifi = true)
        h.connector.libraryResult = library(1)
        h.start()
        h.wifiState(PlayerState(libraryRevision = 1))
        h.bleState(PlayerState(libraryRevision = 1))
        assertEquals(library(1), h.ui.library)
        h.connector.answering = emptySet()
        h.wifiLink.close()
        runCurrent()
        h.bleState(PlayerState(libraryRevision = 1))
        advanceTimeBy(500)
        assertTrue(h.ble.requests.isEmpty())
        assertEquals(library(1), h.ui.library)
        // A new revision is fetched over Bluetooth.
        h.bleState(PlayerState(libraryRevision = 2))
        advanceTimeBy(500)
        assertEquals(listOf<BleRequest>(BleRequest.GetLibrary), h.ble.requests)
    }

    @Test fun aLibraryFetchOverBluetoothIsLeftToWiFiWhenWiFiTakesOver() = runTest {
        val h = harness()
        h.connector.libraryResult = library(1)
        h.start()
        h.bleState(PlayerState(libraryRevision = 1))
        advanceTimeBy(500)
        assertEquals(listOf<BleRequest>(BleRequest.GetLibrary), h.ble.requests) // and it takes its time
        h.connector.answering = setOf(ANDROID)
        advanceTimeBy(3_000) // the next Wi-Fi attempt (at 2.5 s) finds it
        h.wifiState(PlayerState(libraryRevision = 1))
        assertEquals(1, h.connector.libraryCalls)
        assertEquals(library(1), h.ui.library)
    }

    @Test fun neitherThumbnailsNorTheCameraOverBluetooth() = runTest {
        val h = harness()
        h.connector.thumbResult = byteArrayOf(1)
        h.start()
        h.bleState(PlayerState(cameraOn = true, videoId = "v1"))
        advanceTimeBy(5_000)
        h.bleState(PlayerState(cameraOn = true, videoId = "v1"))
        assertNull(h.vm.thumb("v1"))
        assertTrue(h.connector.thumbCalls.isEmpty())
        assertTrue(h.connector.cameraHosts.isEmpty())
        assertNull(h.vm.cameraFrame.value)
    }

    @Test fun thePairingHintWaitsForWiFisFirstTry() = runTest {
        val h = harness(paired = false)
        h.vm.start()
        advanceTimeBy(1_000)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.ui.pairing) // Bluetooth already knows, but Wi-Fi may still answer
        advanceTimeBy(1_000) // the first find ends at 1 500 ms
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertEquals(0, h.player.subscribes)
        advanceTimeBy(10_000)
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
    }

    @Test fun pairingIsShownAtOnceAndEndsConnected() = runTest {
        val h = harness(paired = false, pairing = true)
        h.player.subscribeHangs = true // the prompts are up
        h.vm.start()
        advanceTimeBy(100)
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        h.player.subscribeHangs = false
        advanceTimeBy(60_000) // nobody accepted in time: tried again
        advanceTimeBy(3_000)
        assertNull(h.ui.pairing)
        assertEquals(PLAYER, h.store.pairedPlayer)
        h.bleState(PlayerState())
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(Transport.Bluetooth, h.ui.transport)
    }

    @Test fun noPairingHintWhileConnectedOverWiFi() = runTest {
        val h = harness(wifi = true, paired = false)
        h.start()
        repeat(5) {
            h.wifiState(PlayerState())
            advanceTimeBy(2_000)
            assertNull(h.ui.pairing)
        }
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.connector.links.size)
        assertEquals(0, h.player.subscribes)
    }

    @Test fun pairingCanHappenWhileConnectedOverWiFi() = runTest {
        val h = harness(wifi = true, paired = false)
        h.start()
        h.wifiState(PlayerState())
        h.player.info = BleInfo(pairing = true, player = "00112233445566ff") // a parent opened "Add a Bluetooth remote"
        advanceTimeBy(1_100)
        h.wifiState(PlayerState())
        assertEquals(PLAYER, h.store.pairedPlayer)
        assertEquals(Transport.WiFi, h.ui.transport)
        h.bleState(PlayerState())
        h.connector.answering = emptySet()
        h.wifiLink.close()
        runCurrent()
        assertEquals(Transport.Bluetooth, h.ui.transport)
    }

    @Test fun anotherVersionOverBluetoothIsAMismatchUnlessWiFiSaysOtherwise() = runTest {
        val h = harness()
        h.player.info = BleInfo(protocol = PROTOCOL_VERSION + 1, pairing = false, player = "00112233445566ff")
        h.start()
        assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
        assertEquals(0, h.player.subscribes)
        h.connector.answering = setOf(ANDROID)
        advanceTimeBy(3_000) // the next Wi-Fi attempt (at 2.5 s) finds it
        h.wifiState(PlayerState())
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(Transport.WiFi, h.ui.transport)
    }

    @Test fun aMismatchingStateOverBluetoothIsAMismatchAndSendsNothing() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(protocolVersion = PROTOCOL_VERSION + 1))
        assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
        h.vm.send(Command.Play)
        advanceTimeBy(500)
        assertTrue(h.ble.requests.isEmpty())
    }

    @Test fun aPlayerThatForgetsThisPhoneBringsBackThePairingHint() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState())
        h.ble.reply(BleReply.Error(BleReply.Error.NOT_PAIRED))
        runCurrent()
        assertNull(h.store.pairedPlayer)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(5_000)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertEquals(1, h.player.subscribes) // and nothing that could prompt
    }

    @Test fun withoutBluetoothEverythingIsAsBefore() = runTest {
        for (radio in listOf(BleRadio.Off, BleRadio.Unauthorized, BleRadio.Unsupported)) {
            val h = harness()
            h.central.radio.value = radio
            h.vm.start()
            advanceTimeBy(7_499)
            assertEquals(ConnectionStatus.Searching, h.ui.status, "$radio")
            advanceTimeBy(1)
            runCurrent()
            assertEquals(ConnectionStatus.NotConnected, h.ui.status, "$radio")
            assertNull(h.ui.pairing)
            assertEquals(0, h.central.scans)
            h.vm.stop()
        }
    }

    @Test fun stopEndsBluetoothToo() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState())
        h.vm.stop()
        runCurrent()
        assertTrue(h.ble.disconnected)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        val connects = h.central.connects.size
        advanceTimeBy(60_000)
        assertEquals(connects, h.central.connects.size)
        assertEquals(0, h.central.scanning)
        h.vm.start()
        advanceTimeBy(100)
        h.bleState(PlayerState(volume = 6))
        assertEquals(Transport.Bluetooth, h.ui.transport)
        assertEquals(6, h.ui.player?.volume)
    }

    @Test fun stopWhileShowingTheHintClearsIt() = runTest {
        val h = harness(paired = false)
        h.vm.start()
        advanceTimeBy(5_000)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        h.vm.stop()
        runCurrent()
        assertNull(h.ui.pairing)
        assertTrue(h.ble.disconnected)
    }

    @Test fun aBluetoothLinkThatIsRefusedAWriteForgetsThePairing() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState())
        h.player.writeOutcomes += BleFailure.NotAuthorized
        h.vm.send(Command.Play)
        advanceTimeBy(100)
        assertNull(h.store.pairedPlayer)
        assertTrue(h.ble.disconnected)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
    }
}

/** Every value of [RemoteViewModel.ui], none skipped. */
private fun CoroutineScope.launchCollect(vm: RemoteViewModel, block: (RemoteUiState) -> Unit) =
    launch(Dispatchers.Unconfined) { vm.ui.collect { block(it) } }
