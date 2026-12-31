package app.backseat.remote

import app.backseat.protocol.BleInfo
import app.backseat.protocol.Command
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.HandshakeWire
import app.backseat.remote.ble.BleRadio
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.ble.FakeBleCentral
import app.backseat.remote.ble.FakeBleConnection
import app.backseat.remote.ble.FakePlayer
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.PairOutcome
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val ANDROID = "172.20.10.5"
private const val PERIPHERAL = "peripheral-1"
private const val CODE = "123456"

class RemoteViewModelBluetoothTest {

    /**
     * Wi-Fi ([FakeConnector]) and Bluetooth ([FakeBleCentral]) reach the same player, [PLAYER_ID], with
     * one pairing store: [stored] is this remote's pairing, and [knows] whether the player over Bluetooth
     * knows it.
     */
    private class Harness(
        private val scope: TestScope,
        wifi: Boolean,
        stored: Pairing?,
        knows: Boolean,
        pairing: Boolean,
        inReach: Boolean,
    ) {
        val connector = FakeConnector().apply {
            answering = if (wifi) setOf(ANDROID) else emptySet()
            pairingOpen = pairing
            clock = { scope.currentTime }
        }
        val central = FakeBleCentral()
        val player = central.add(
            FakePlayer(PERIPHERAL, PLAYER_ID).apply {
                info = BleInfo(pairing = pairing, player = PLAYER_ID)
                code = CODE
                firstState = null // each test sends the first state itself
                if (knows && stored != null) knows(stored)
            },
            inReach,
        )
        val pairings = pairingStore(stored)
        val output = FakeSoundOutput()
        val vm = RemoteViewModel(
            connector, Discovery(connector), FakeHostStore(), pairings, "Test", scope.backgroundScope,
            bluetooth = BluetoothFinder(central, pairings, "Test"), soundOutput = output,
        )
        val ui get() = vm.ui.value
        val ble: FakeBleConnection get() = central.connection
        val wifiLink get() = connector.links.last()
        val commands get() = ble.requests.filterIsInstance<Request.Cmd>().map { it.command }

        /** Starts, with the Bluetooth session up (Wi-Fi, if any, opened too) and nothing reported yet. */
        fun start() {
            vm.start()
            scope.advanceTimeBy(100)
        }

        fun submit(code: String = CODE) {
            vm.submitCode(code)
            scope.runCurrent()
        }

        fun bleState(state: PlayerState) {
            ble.state(state)
            scope.runCurrent()
        }

        fun wifiState(state: PlayerState) {
            wifiLink.push(state)
            scope.runCurrent()
        }

        /** Every value [ui] takes from now on, none skipped. */
        fun record(): List<RemoteUiState> {
            val seen = mutableListOf<RemoteUiState>()
            scope.backgroundScope.launch(Dispatchers.Unconfined) { vm.ui.collect { seen += it } }
            return seen
        }
    }

    private fun TestScope.harness(
        wifi: Boolean = false,
        stored: Pairing? = pairingWith(PLAYER_ID),
        knows: Boolean = true,
        pairing: Boolean = false,
        inReach: Boolean = true,
    ) = Harness(this, wifi, stored, knows, pairing, inReach)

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
        assertTrue(h.ble.inSession)
        assertEquals(ConnectionStatus.Searching, h.ui.status) // a session, but nothing reported yet
        h.bleState(PlayerState(volume = 4))
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(Transport.Bluetooth, h.ui.transport)
        assertEquals(4, h.ui.player?.volume)
        assertNull(h.vm.host) // no thumbnails, no camera
        assertNull(h.ui.pairing)
    }

    @Test fun overBluetoothThereIsNothingToHearSoSoundBeeps() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(soundAvailable = true))
        h.vm.setSound(true)
        runCurrent()
        repeat(11) {
            advanceTimeBy(1_000)
            h.bleState(PlayerState(soundAvailable = true))
        }
        assertEquals(0, h.connector.sounds.size)
        assertEquals(SoundStatus.Lost, h.vm.sound.value)
        assertTrue(h.output.beeps > 0)
    }

    @Test fun leftWithSoundOnBluetoothRestsUntilTheAppIsBack() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(soundAvailable = true))
        h.vm.setSound(true)
        runCurrent()
        h.vm.pause()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status) // no stale state is left behind
        val connected = h.central.connection
        advanceTimeBy(20_000)
        runCurrent()
        assertSame(connected, h.central.connection)
        assertTrue(connected.disconnected)
        h.vm.resume()
        advanceTimeBy(2_000)
        h.bleState(PlayerState(soundAvailable = true))
        assertEquals(Transport.Bluetooth, h.ui.transport)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
    }

    @Test fun commandsGoOverBluetoothAndChangeNothingByThemselves() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(locked = false))
        h.vm.send(Command.SetLock(true))
        h.vm.send(Command.VolumeStep(1))
        advanceTimeBy(1_000)
        assertEquals(listOf(Command.SetLock(true), Command.VolumeStep(1)), h.commands)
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
        assertTrue(h.commands.isEmpty())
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
        assertTrue(h.commands.isEmpty())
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
        assertEquals(listOf<Command>(Command.Pause), h.commands)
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
        assertTrue(h.commands.isEmpty())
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
        assertEquals(listOf<Request>(Request.GetLibrary), h.ble.requests)
        h.ble.reply(Reply.Library(library(1)))
        runCurrent()
        assertEquals(library(1), h.ui.library)
        repeat(3) { h.bleState(PlayerState(libraryRevision = 1)) }
        advanceTimeBy(500)
        assertEquals(1, h.ble.requests.size)
        h.bleState(PlayerState(libraryRevision = 2))
        advanceTimeBy(500)
        assertEquals(listOf<Request>(Request.GetLibrary, Request.GetLibrary), h.ble.requests)
        assertEquals(0, h.connector.libraryCalls)
    }

    @Test fun aLibraryTooLargeForBluetoothIsAskedForAgainLater() = runTest {
        val h = harness()
        h.start()
        h.bleState(PlayerState(libraryRevision = 1))
        advanceTimeBy(500)
        h.ble.reply(Reply.Error(Reply.Error.TOO_LARGE))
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
        assertEquals(listOf<Request>(Request.GetLibrary), h.ble.requests)
    }

    @Test fun aLibraryFetchOverBluetoothIsLeftToWiFiWhenWiFiTakesOver() = runTest {
        val h = harness()
        h.connector.libraryResult = library(1)
        h.start()
        h.bleState(PlayerState(libraryRevision = 1))
        advanceTimeBy(500)
        assertEquals(listOf<Request>(Request.GetLibrary), h.ble.requests) // and it takes its time
        h.connector.answering = setOf(ANDROID)
        advanceTimeBy(3_000) // the next Wi-Fi attempt (at 2.5 s) finds it
        h.wifiState(PlayerState(libraryRevision = 1))
        assertEquals(1, h.connector.libraryCalls)
        assertEquals(library(1), h.ui.library)
        assertFalse(h.ble.disconnected) // the request was out: giving up its answer leaves the link as it is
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
        assertTrue(h.ble.requests.none { it is Request.GetThumb })
    }

    @Test fun thePairingHintWaitsForWiFisFirstTry() = runTest {
        val h = harness(stored = null)
        h.vm.start()
        advanceTimeBy(1_000)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.ui.pairing) // Bluetooth offers its player already, but Wi-Fi may still answer
        advanceTimeBy(1_000) // the first find ends at 1 500 ms
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertTrue(h.player.hellos.isEmpty())
        advanceTimeBy(10_000)
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
    }

    @Test fun aCodeGoesToBluetoothWhenWifiHasNoOffer() = runTest {
        val h = harness(stored = null, pairing = true)
        h.player.firstState = PlayerState(volume = 7)
        h.vm.start()
        advanceTimeBy(100)
        assertEquals(PairingHint.EnterCode, h.ui.pairing) // an open offer shows at once
        h.submit()
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        advanceTimeBy(1_000)
        val made = assertNotNull(h.pairings.pairing)
        assertEquals(PLAYER_ID, made.playerId)
        assertEquals("Test", h.player.names[made.remoteId])
        assertTrue(h.connector.pairCalls.isEmpty())
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(Transport.Bluetooth, h.ui.transport)
        assertEquals(7, h.ui.player?.volume)
        assertNull(h.ui.pairing)
        assertEquals(1, h.central.connections.size) // paired and connected on one connection
        assertEquals(1, h.ui.codeTries)
    }

    @Test fun aPairingTheBluetoothPlayerKeptIsKeptHereWhenStoppedBeforeItsLastWriteIsAnswered() = runTest {
        val h = harness(stored = null, pairing = true)
        h.player.hangsAfterKeepingAPairing = true
        h.vm.start()
        advanceTimeBy(100)
        h.submit()
        advanceTimeBy(1_000)
        val kept = h.player.remotes.keys.single() // the player has it, and its answer to the last write is late
        h.vm.stop() // the app goes to the background
        runCurrent()
        val made = assertNotNull(h.pairings.pairing, "the pairing was lost with the cancelled write")
        assertEquals(kept, made.remoteId)
        assertEquals(PLAYER_ID, made.playerId)
    }

    @Test fun wifiOfferWinsWhenBothAreOpen() = runTest {
        val h = harness(wifi = true, stored = null, pairing = true)
        val made = pairingWith(PLAYER_ID, key = 7)
        h.connector.pairOutcome = PairOutcome.Paired(made)
        h.player.knows(made) // the player keeps what it paired, whichever link that was over
        h.start()
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        h.submit()
        assertEquals(listOf(ANDROID to CODE), h.connector.pairCalls)
        assertSame(made, h.pairings.pairing)
        // Both links connect with it: Wi-Fi at once, Bluetooth on the connection it already has.
        advanceTimeBy(500)
        assertEquals(listOf(made.remoteId), h.player.hellos)
        assertEquals(1, h.central.connections.size)
        h.wifiState(PlayerState())
        assertEquals(Transport.WiFi, h.ui.transport)
        h.bleState(PlayerState())
        h.connector.answering = emptySet()
        h.wifiLink.close()
        runCurrent()
        assertEquals(Transport.Bluetooth, h.ui.transport)
        // The first message over Bluetooth was the Hello: no exchange before it. (Sealed ones after it start with any byte.)
        assertEquals(HandshakeWire.HELLO, h.player.connection.received.first()[0].toInt(), "the code went over Bluetooth too")
    }

    @Test fun aWrongCodeOverBluetoothShowsNoMatchAndTheEntryAgain() = runTest {
        val h = harness(stored = null, pairing = true)
        h.vm.start()
        advanceTimeBy(100)
        h.submit("654321")
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        assertEquals(0, h.ui.codeTries)
        advanceTimeBy(1_000)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
        assertEquals(1, h.ui.codeTries)
        assertNull(h.pairings.pairing)
    }

    @Test fun aPairingOverBluetoothThePlayerRefusesAtOnceShowsTheEntryAgain() = runTest {
        // The player never kept this remote (its closing message was lost, say): the new pairing is refused.
        val h = harness(stored = null, pairing = true)
        h.player.keepsPairings = false
        h.vm.start()
        advanceTimeBy(100)
        h.submit()
        advanceTimeBy(1_000)
        val made = assertNotNull(h.pairings.pairing) // kept, as any refused pairing is
        assertEquals(listOf(made.remoteId), h.player.hellos)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertEquals(1, h.ui.codeTries)
        // Nor across the 10 s retry, refused again.
        val seen = h.record()
        advanceTimeBy(10_500)
        assertEquals(2, h.player.hellos.size)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertTrue(seen.none { it.pairing == PairingHint.Pairing }, "back on Pairing: $seen")
        assertEquals(1, h.ui.codeTries)
        // And a code can be tried again.
        h.submit("654321")
        advanceTimeBy(1_000)
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
        assertEquals(2, h.ui.codeTries)
    }

    @Test fun aConnectOverBluetoothThatFailsAfterPairingDoesNotStayOnPairing() = runTest {
        for (failure in listOf("the Hello gets no answer", "the connection drops in the handshake", "the link ends before a state")) {
            val h = harness(stored = null, pairing = true)
            if (failure != "the link ends before a state") h.player.silentToHello = true
            h.vm.start()
            advanceTimeBy(100)
            h.submit()
            advanceTimeBy(400) // paired, and the Hello sent
            assertNotNull(h.pairings.pairing, failure)
            assertEquals(1, h.player.hellos.size, failure)
            assertEquals(PairingHint.Pairing, h.ui.pairing, failure)
            when (failure) {
                "the Hello gets no answer" -> Unit
                "the connection drops in the handshake" -> h.ble.drop()
                "the link ends before a state" -> {
                    assertTrue(h.ble.inSession, failure)
                    h.ble.drop()
                }
            }
            advanceTimeBy(5_000)
            assertTrue(h.ui.pairing != PairingHint.Pairing, "$failure: ${h.ui}")
            assertEquals(1, h.ui.codeTries, failure)
            // Nothing is being tried from now on, retries included: never "Pairing…" again.
            h.player.silentToHello = false
            h.player.remotes.clear() // refused from now on
            val seen = h.record()
            advanceTimeBy(30_000)
            assertTrue(h.central.connections.size > 1, failure)
            assertTrue(seen.none { it.pairing == PairingHint.Pairing }, "$failure: $seen")
            assertEquals(1, h.ui.codeTries, failure)
            h.vm.stop()
        }
    }

    @Test fun aRightCodeOverBluetoothCountsOnlyWhenTheConnectAfterItIsOver() = runTest {
        val h = harness(stored = null, pairing = true)
        h.vm.start()
        advanceTimeBy(100)
        h.submit()
        val seen = h.record()
        advanceTimeBy(1_000)
        // Paired, the session up, no state yet: still "Pairing…", and the entry has not been told to empty.
        assertTrue(h.ble.inSession)
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        assertEquals(0, h.ui.codeTries)
        h.bleState(PlayerState(volume = 4))
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.ui.codeTries)
        val beforeConnected = seen.takeWhile { it.status != ConnectionStatus.Connected }
        assertTrue(beforeConnected.all { it.pairing == PairingHint.Pairing }, "the hint left Pairing: $beforeConnected")
        h.ble.drop()
        runCurrent()
        assertEquals(1, h.ui.codeTries)
    }

    @Test fun aWiFiAttemptThatEndsDoesNotEndTheConnectAfterABluetoothPairing() = runTest {
        // No Wi-Fi: the pairing wakes the Wi-Fi loop, whose search fails within 1.5 s; Bluetooth is slower here.
        val h = harness(stored = null, pairing = true)
        h.player.silentToHello = true // the Welcome takes its time
        h.vm.start()
        advanceTimeBy(100)
        h.submit()
        advanceTimeBy(400) // paired, and the Hello sent
        assertNotNull(h.pairings.pairing)
        val seen = h.record()
        advanceTimeBy(3_000)
        assertTrue(h.connector.pinged.isNotEmpty())
        assertTrue(seen.all { it.pairing == PairingHint.Pairing }, "the hint left Pairing: $seen")
        h.vm.stop()
    }

    @Test fun stoppingWhileTheConnectAfterABluetoothCodeRunsCountsOnce() = runTest {
        val h = harness(stored = null, pairing = true)
        h.player.silentToHello = true
        h.vm.start()
        advanceTimeBy(100)
        h.submit()
        advanceTimeBy(400)
        assertNotNull(h.pairings.pairing)
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        assertEquals(0, h.ui.codeTries)
        h.vm.stop()
        runCurrent()
        assertEquals(1, h.ui.codeTries)
        assertTrue(h.ble.disconnected)
    }

    @Test fun noPairingHintWhileConnectedOverWiFi() = runTest {
        val h = harness(wifi = true, knows = false)
        h.start()
        repeat(5) {
            h.wifiState(PlayerState())
            advanceTimeBy(2_000)
            assertNull(h.ui.pairing)
        }
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.connector.links.size)
        assertTrue(h.player.hellos.isNotEmpty()) // Bluetooth was refused, and offers its player meanwhile
    }

    @Test fun anotherVersionOverBluetoothIsAMismatchUnlessWiFiSaysOtherwise() = runTest {
        val h = harness()
        h.player.info = BleInfo(protocol = PROTOCOL_VERSION + 1, pairing = false, player = PLAYER_ID)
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
        val stored = pairingWith(PLAYER_ID)
        val h = harness(stored = stored)
        h.start()
        h.bleState(PlayerState())
        h.player.forget(stored.remoteId) // a parent removed this remote on the player
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(5_000)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertSame(stored, h.pairings.pairing) // kept: "not known" is not authenticated
        assertEquals(2, h.player.hellos.size)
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
        val h = harness(stored = null)
        h.vm.start()
        advanceTimeBy(5_000)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        h.vm.stop()
        runCurrent()
        assertNull(h.ui.pairing)
        assertTrue(h.ble.disconnected)
    }

    @Test fun aFailedWriteOverBluetoothEndsTheLinkAndKeepsThePairing() = runTest {
        val stored = pairingWith(PLAYER_ID)
        val h = harness(stored = stored)
        h.start()
        h.bleState(PlayerState())
        h.player.writeFailures = 1
        h.vm.send(Command.Play)
        advanceTimeBy(100)
        assertSame(stored, h.pairings.pairing)
        assertTrue(h.central.connections.first().disconnected)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
    }
}

/** Every value of [RemoteViewModel.ui], none skipped. */
private fun CoroutineScope.launchCollect(vm: RemoteViewModel, block: (RemoteUiState) -> Unit) =
    launch(Dispatchers.Unconfined) { vm.ui.collect { block(it) } }
