package app.backseat.child.ble

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeBattery
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.core.video
import app.backseat.protocol.BLE_MAX_MESSAGE_BYTES
import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleReply
import app.backseat.protocol.BleRequest
import app.backseat.protocol.Command
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BleLinkTest {

    private val port = FakeBlePort()
    private val store = FakeStore().apply { pin = "1234" }
    private val engine = FakeEngine()
    private val device = FakeDevice(volume = 5, volumeMax = 15)
    private val camera = FakeCamera()
    private val battery = FakeBattery()
    private val logs = mutableListOf<String>()

    private lateinit var controller: CarController

    private suspend fun TestScope.link(): BleLink {
        controller = CarController(engine, device, store, FakeSource(listOf(video("a"), video("b"))), camera, backgroundScope, battery = battery)
        controller.refreshLibrary()
        val link = BleLink(
            port = port,
            controller = controller,
            store = store,
            scope = backgroundScope,
            clock = { testScheduler.currentTime },
            wallClock = { WALL + testScheduler.currentTime },
            log = { logs += it },
        )
        link.start()
        runCurrent()
        return link
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** [address] is bonded and on the allow-list, as after pairing. */
    private fun allowed(address: String) {
        port.bonded += address
        store.bluetoothRemotes += BluetoothRemote(address, null, 1)
    }

    private fun TestScope.subscribe(address: String, on: Boolean = true): Int = port.subscribe(address, on).also { runCurrent() }

    private fun TestScope.write(address: String, request: BleRequest): List<Int> = port.write(address, request).also { runCurrent() }

    private fun TestScope.command(address: String, command: Command) = write(address, BleRequest.Cmd(command))

    // --- Authorization ---

    @Test fun aStrangerIsRefusedAndSentNothing() = runTest {
        link()
        val ids = command(STRANGER, Command.VolumeStep(1)) + subscribe(STRANGER)
        ids.forEach { assertEquals(false, port.answerTo(it)) }
        assertEquals(5, controller.state.value.volume)
        assertTrue(port.sent[STRANGER].isNullOrEmpty())
        advance(10_000)
        assertTrue(port.sent[STRANGER].isNullOrEmpty())
    }

    @Test fun bondedButNotAddedIsRefused() = runTest {
        // Someone accepted a pairing dialog on the player by mistake: bonded, but no parent added it.
        link()
        port.bonded += STRANGER
        val ids = command(STRANGER, Command.SetLock(false)) + subscribe(STRANGER)
        ids.forEach { assertEquals(false, port.answerTo(it)) }
        assertTrue(port.sent[STRANGER].isNullOrEmpty())
        assertTrue(store.bluetoothRemotes.isEmpty())
    }

    @Test fun addedButNoLongerBondedIsRefused() = runTest {
        link()
        store.bluetoothRemotes = listOf(BluetoothRemote(STRANGER, null, 1))
        val ids = command(STRANGER, Command.VolumeStep(1)) + subscribe(STRANGER)
        ids.forEach { assertEquals(false, port.answerTo(it)) }
        assertEquals(5, controller.state.value.volume)
    }

    @Test fun nothingIsKeptForARefusedPhone() = runTest {
        // The first fragment comes while refused; once allowed, the rest must not complete it.
        link()
        port.bonded += DAD
        val fragments = BleFraming.split(BleCodec.encode(BleRequest.Cmd(Command.VolumeStep(1))), 20)
        assertTrue(fragments.size > 1)
        val first = port.writeFragment(DAD, fragments[0])
        runCurrent()
        assertEquals(false, port.answerTo(first))
        store.bluetoothRemotes = listOf(BluetoothRemote(DAD, null, 1))
        fragments.drop(1).forEach { port.writeFragment(DAD, it) }
        runCurrent()
        assertEquals(5, controller.state.value.volume)
    }

    @Test fun anAddedRemoteControlsThePlayer() = runTest {
        link()
        allowed(DAD)
        val ids = command(DAD, Command.VolumeStep(2))
        ids.forEach { assertEquals(true, port.answerTo(it)) }
        assertEquals(7, controller.state.value.volume)
        command(DAD, Command.PlayVideo("b"))
        assertEquals("b", controller.state.value.videoId)
    }

    @Test fun remotesAddedEarlierAreKnownAfterARestart() = runTest {
        store.bluetoothRemotes = listOf(BluetoothRemote(DAD, "Dad", 1))
        port.bonded += DAD
        val link = link()
        assertEquals(listOf(BluetoothRemote(DAD, "Dad", 1)), link.remotes.value)
        command(DAD, Command.VolumeStep(1))
        assertEquals(6, controller.state.value.volume)
    }

    // --- Pairing mode ---

    @Test fun infoSaysWhetherPairingIsOpen() = runTest {
        val link = link()
        assertFalse(port.pairingInfo())
        assertEquals(1, port.infoValue()?.link)
        assertEquals(2, port.infoValue()?.protocol)
        link.openPairing()
        runCurrent()
        assertTrue(port.pairingInfo())
    }

    @Test fun pairingAddsTheFirstBondedPhoneThatWritesAndCloses() = runTest {
        val link = link()
        link.openPairing()
        runCurrent()
        advance(5_000)
        port.bonded += DAD
        port.names[DAD] = "Dad's iPhone"
        val ids = command(DAD, Command.VolumeStep(1))
        ids.forEach { assertEquals(true, port.answerTo(it)) }
        assertEquals(6, controller.state.value.volume)
        val added = BluetoothRemote(DAD, "Dad's iPhone", WALL + 5_000)
        assertEquals(listOf(added), store.bluetoothRemotes)
        assertEquals(listOf(added), link.remotes.value)
        assertNull(link.pairingEndsAt.value)
        assertFalse(port.pairingInfo())
    }

    @Test fun pairingAddsAPhoneThatSubscribes() = runTest {
        val link = link()
        link.openPairing()
        runCurrent()
        port.bonded += DAD
        assertEquals(true, port.answerTo(subscribe(DAD)))
        assertEquals(listOf(DAD), link.remotes.value.map { it.address })
        assertEquals(1, port.states(DAD).size)
    }

    @Test fun pairingAddsOnlyOnePhone() = runTest {
        val link = link()
        link.openPairing()
        runCurrent()
        port.bonded += DAD
        port.bonded += MUM
        command(DAD, Command.VolumeStep(1))
        command(MUM, Command.VolumeStep(1)).forEach { assertEquals(false, port.answerTo(it)) }
        assertEquals(listOf(DAD), link.remotes.value.map { it.address })
        assertEquals(6, controller.state.value.volume)
    }

    @Test fun pairingNeverAddsAPhoneThatIsNotBonded() = runTest {
        val link = link()
        link.openPairing()
        runCurrent()
        command(STRANGER, Command.VolumeStep(1)).forEach { assertEquals(false, port.answerTo(it)) }
        assertEquals(false, port.answerTo(subscribe(STRANGER)))
        assertTrue(link.remotes.value.isEmpty())
        assertTrue(port.pairingInfo()) // still open for the right phone
    }

    @Test fun aRemoteAlreadyAddedDoesNotClosePairing() = runTest {
        val link = link()
        allowed(DAD)
        link.openPairing()
        runCurrent()
        command(DAD, Command.VolumeStep(1))
        assertTrue(port.pairingInfo())
        assertEquals(1, store.bluetoothRemotes.size)
    }

    @Test fun pairingEndsAfterTwoMinutes() = runTest {
        val link = link()
        link.openPairing()
        runCurrent()
        assertEquals(testScheduler.currentTime + 120_000, link.pairingEndsAt.value)
        advance(119_999)
        assertTrue(port.pairingInfo())
        advance(1)
        assertNull(link.pairingEndsAt.value)
        assertFalse(port.pairingInfo())
        port.bonded += DAD
        command(DAD, Command.VolumeStep(1)).forEach { assertEquals(false, port.answerTo(it)) }
        assertTrue(link.remotes.value.isEmpty())
    }

    @Test fun openingAgainGivesTwoMinutesFromThen() = runTest {
        val link = link()
        link.openPairing()
        runCurrent()
        advance(100_000)
        link.openPairing()
        runCurrent()
        advance(100_000)
        assertTrue(port.pairingInfo())
        advance(20_000)
        assertFalse(port.pairingInfo())
    }

    @Test fun closePairingEndsItAtOnce() = runTest {
        val link = link()
        link.openPairing()
        runCurrent()
        link.closePairing()
        runCurrent()
        assertNull(link.pairingEndsAt.value)
        port.bonded += DAD
        command(DAD, Command.VolumeStep(1)).forEach { assertEquals(false, port.answerTo(it)) }
    }

    // --- Sessions ---

    @Test fun subscribingSendsTheFullStateAtOnce() = runTest {
        link()
        allowed(DAD)
        assertEquals(true, port.answerTo(subscribe(DAD)))
        assertEquals(listOf(controller.state.value), port.states(DAD))
    }

    @Test fun everyChangeIsSent() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        command(DAD, Command.VolumeStep(1))
        command(DAD, Command.VolumeStep(1))
        assertEquals(listOf(5, 6, 7), port.states(DAD).map { it.volume })
    }

    @Test fun aBatteryChangeIsSentLikeAnyOther() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        battery.emit(19)
        runCurrent()
        battery.emit(19, charging = true)
        runCurrent()
        assertEquals(listOf(null to false, 19 to false, 19 to true), port.states(DAD).map { it.batteryPercent to it.charging })
    }

    @Test fun aQuietPlayerSendsTheStateEveryTwoSeconds() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        assertEquals(1, port.states(DAD).size)
        advance(1_999)
        assertEquals(1, port.states(DAD).size)
        advance(1)
        assertEquals(2, port.states(DAD).size)
        advance(2_000)
        assertEquals(3, port.states(DAD).size)
        assertEquals(controller.state.value, port.states(DAD).last())
    }

    @Test fun theHeartbeatCountsFromTheLastMessage() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        advance(1_500)
        command(DAD, Command.VolumeStep(1)) // a state goes out at 1.5 s
        advance(1_999)
        assertEquals(2, port.states(DAD).size)
        advance(1)
        assertEquals(3, port.states(DAD).size)
    }

    @Test fun eachFragmentWaitsForTheLastOneToBeSent() = runTest {
        link()
        allowed(DAD)
        port.autoAck = false
        subscribe(DAD)
        assertEquals(1, port.sent[DAD]!!.size)
        runCurrent()
        assertEquals(1, port.sent[DAD]!!.size) // nothing more until the first one is out
        repeat(3) {
            port.ack(DAD)
            runCurrent()
        }
        assertEquals(4, port.sent[DAD]!!.size)
        assertFalse(port.overlapped)
    }

    @Test fun fragmentsAreAsLargeAsThePhoneTakes() = runTest {
        link()
        allowed(DAD)
        port.sizes[DAD] = 182
        subscribe(DAD)
        val fragments = port.sent[DAD]!!
        assertTrue(fragments.all { it.size <= 182 })
        assertEquals(182, fragments.first().size)
        assertEquals(1, port.states(DAD).size)
    }

    @Test fun aSlowLinkGetsTheNewestStateNotABacklog() = runTest {
        link()
        allowed(DAD)
        port.autoAck = false
        subscribe(DAD)
        // While the first state is still going out, the volume changes five times.
        repeat(5) { controller.handle(Command.VolumeStep(1)) }
        runCurrent()
        while (port.inFlight(DAD) && port.states(DAD).size < 2) {
            port.ack(DAD)
            runCurrent()
        }
        assertEquals(listOf(5, 10), port.states(DAD).map { it.volume })
    }

    @Test fun getLibraryIsAnswered() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        write(DAD, BleRequest.GetLibrary)
        val libraries = port.replies(DAD).filterIsInstance<BleReply.Library>()
        assertEquals(listOf(controller.library()), libraries.map { it.library })
    }

    @Test fun messagesNeverInterleave() = runTest {
        link()
        allowed(DAD)
        port.autoAck = false
        subscribe(DAD)
        // A library request and state changes arrive while the first state is part-way out.
        port.ack(DAD)
        runCurrent()
        write(DAD, BleRequest.GetLibrary)
        command(DAD, Command.VolumeStep(1))
        while (port.inFlight(DAD)) {
            port.ack(DAD)
            runCurrent()
        }
        val replies = port.replies(DAD) // fails on any interleaving
        assertEquals(3, replies.size)
        assertTrue(replies[0] is BleReply.State)
        assertTrue(replies[1] is BleReply.Library) // the answer goes before the next state
        assertEquals(6, (replies[2] as BleReply.State).state.volume)
    }

    @Test fun withoutASubscriptionCommandsStillWork() = runTest {
        link()
        allowed(DAD)
        write(DAD, BleRequest.GetLibrary)
        command(DAD, Command.VolumeStep(1))
        assertEquals(6, controller.state.value.volume)
        assertTrue(port.sent[DAD].isNullOrEmpty())
    }

    @Test fun aBadMessageIsAnsweredWithAnError() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        port.writeBytes(DAD, """{"type":"Bogus"}""".encodeToByteArray())
        runCurrent()
        assertEquals(BleReply.Error("bad_message"), port.replies(DAD).last())
    }

    @Test fun aTooLargeMessageIsAnsweredWithAnError() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        port.writeBytes(DAD, ByteArray(BLE_MAX_MESSAGE_BYTES + 1) { ' '.code.toByte() }, size = 512)
        runCurrent()
        assertEquals(BleReply.Error("too_large"), port.replies(DAD).last())
        // And the link goes on.
        command(DAD, Command.VolumeStep(1))
        assertEquals(6, controller.state.value.volume)
    }

    @Test fun aReplyTooLargeToSendBecomesAnError() = runTest {
        // About 300 bytes a video: well over 128 KB.
        val videos = List(600) { video("v$it-" + "x".repeat(150)) }
        controller = CarController(engine, device, store, FakeSource(videos), camera, backgroundScope)
        controller.refreshLibrary()
        val link = BleLink(port, controller, store, backgroundScope, clock = { testScheduler.currentTime })
        link.start()
        allowed(DAD)
        port.sizes[DAD] = 512
        subscribe(DAD)
        write(DAD, BleRequest.GetLibrary)
        assertTrue(BleCodec.encode(BleReply.Library(controller.library())).size > BLE_MAX_MESSAGE_BYTES)
        assertEquals(BleReply.Error("too_large"), port.replies(DAD).filterNot { it is BleReply.State }.single())
    }

    @Test fun severalRemotesSeeTheSameStateAndTheLastCommandWins() = runTest {
        link()
        allowed(DAD)
        allowed(MUM)
        subscribe(DAD)
        subscribe(MUM)
        command(DAD, Command.PlayVideo("a"))
        command(MUM, Command.PlayVideo("b"))
        assertEquals("b", controller.state.value.videoId)
        assertEquals(controller.state.value, port.states(DAD).last())
        assertEquals(controller.state.value, port.states(MUM).last())
    }

    @Test fun oneSlowRemoteDoesNotHoldUpAnother() = runTest {
        link()
        allowed(DAD)
        allowed(MUM)
        port.autoAck = false
        subscribe(DAD) // never acknowledged
        port.autoAck = true
        subscribe(MUM)
        command(MUM, Command.VolumeStep(1))
        assertEquals(listOf(5, 6), port.states(MUM).map { it.volume })
    }

    @Test fun unsubscribingEndsTheSession() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        assertEquals(true, port.answerTo(subscribe(DAD, on = false)))
        val before = port.sent[DAD]!!.size
        command(DAD, Command.VolumeStep(1))
        advance(10_000)
        assertEquals(before, port.sent[DAD]!!.size)
    }

    @Test fun aDisconnectEndsTheSessionAndForgetsAHalfMessage() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        val fragments = BleFraming.split(BleCodec.encode(BleRequest.Cmd(Command.VolumeStep(1))), 20)
        port.writeFragment(DAD, fragments[0])
        port.emit(BleEvent.Disconnected(DAD))
        runCurrent()
        val before = port.sent[DAD]!!.size
        advance(10_000)
        assertEquals(before, port.sent[DAD]!!.size)
        // The rest of the half message, after reconnecting, completes nothing.
        port.emit(BleEvent.Connected(DAD))
        fragments.drop(1).forEach { port.writeFragment(DAD, it) }
        runCurrent()
        assertEquals(5, controller.state.value.volume)
    }

    @Test fun subscribingAgainStartsOverWithTheFullState() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        subscribe(DAD)
        assertEquals(2, port.states(DAD).size)
        advance(2_000)
        assertEquals(3, port.states(DAD).size) // one session's heartbeat, not two
    }

    @Test fun aRefusedNotificationIsTriedAgain() = runTest {
        link()
        allowed(DAD)
        port.acceptNotify = false
        subscribe(DAD)
        advance(100)
        port.acceptNotify = true
        advance(1_000)
        assertEquals(1, port.states(DAD).size)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aFailedNotificationIsTriedAgain() = runTest {
        link()
        allowed(DAD)
        port.autoAck = false
        subscribe(DAD)
        port.ack(DAD, ok = false)
        runCurrent()
        port.autoAck = true // the retry, 100 ms later, and the rest are acknowledged at once
        advance(1_000)
        assertEquals(1, port.states(DAD).size)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aRemoteThatCannotBeSentToIsDisconnected() = runTest {
        link()
        allowed(DAD)
        port.acceptNotify = false
        subscribe(DAD)
        advance(10_000)
        assertEquals(listOf(DAD), port.disconnects)
        // Its session is over: nothing more is tried.
        port.acceptNotify = true
        advance(10_000)
        assertTrue(port.sent[DAD].isNullOrEmpty())
    }

    @Test fun aNotificationNeverConfirmedDisconnects() = runTest {
        link()
        allowed(DAD)
        port.autoAck = false
        subscribe(DAD)
        advance(4_999)
        assertTrue(port.disconnects.isEmpty())
        advance(1)
        assertEquals(listOf(DAD), port.disconnects)
    }

    @Test fun bluetoothGoingAwayEndsEverything() = runTest {
        link()
        allowed(DAD)
        subscribe(DAD)
        port.emit(BleEvent.Stopped)
        runCurrent()
        val before = port.sent[DAD]!!.size
        advance(10_000)
        assertEquals(before, port.sent[DAD]!!.size)
    }

    // --- Forgetting ---

    @Test fun forgettingTellsSubscribedRemotesAndDisconnectsThem() = runTest {
        val link = link()
        allowed(DAD)
        allowed(MUM)
        subscribe(DAD)
        link.forgetRemotes()
        runCurrent()
        assertTrue(store.bluetoothRemotes.isEmpty())
        assertTrue(link.remotes.value.isEmpty())
        assertEquals(BleReply.Error("not_paired"), port.replies(DAD).last())
        assertEquals(listOf(DAD), port.disconnects)
        val before = port.sent[DAD]!!.size
        advance(10_000)
        assertEquals(before, port.sent[DAD]!!.size)
        command(DAD, Command.VolumeStep(1)).forEach { assertEquals(false, port.answerTo(it)) }
        command(MUM, Command.VolumeStep(1)).forEach { assertEquals(false, port.answerTo(it)) }
        assertEquals(5, controller.state.value.volume)
    }

    @Test fun aForgottenRemoteCanBeAddedAgain() = runTest {
        val link = link()
        allowed(DAD)
        link.forgetRemotes()
        runCurrent()
        link.openPairing()
        runCurrent()
        command(DAD, Command.VolumeStep(1)) // still bonded: no new prompt needed
        assertEquals(6, controller.state.value.volume)
        assertEquals(listOf(DAD), link.remotes.value.map { it.address })
    }

    // --- The controller ---

    @Test fun aRemoteSubscribingDuringSleepLeavesTheCameraOff() = runTest {
        link()
        allowed(DAD)
        controller.handle(Command.SetSleep(true))
        controller.handle(Command.SetCamera(false))
        runCurrent()
        assertTrue(controller.state.value.sleeping)
        assertFalse(controller.state.value.cameraOn)
        subscribe(DAD)
        // It cannot show the picture, so nothing is switched on for it.
        assertFalse(controller.state.value.cameraOn)
        assertEquals(0, controller.cameraWatchers.count)
    }

    @Test fun aRefusedSubscriptionDoesNotTouchTheCamera() = runTest {
        link()
        controller.handle(Command.SetSleep(true))
        controller.handle(Command.SetCamera(false))
        runCurrent()
        port.bonded += STRANGER
        subscribe(STRANGER)
        assertFalse(controller.state.value.cameraOn)
    }

    // --- Start and stop ---

    @Test fun stopStopsThePortAndEveryone() = runTest {
        val link = link()
        allowed(DAD)
        subscribe(DAD)
        assertEquals(1, port.started)
        link.stop()
        runCurrent()
        assertEquals(1, port.stopped)
        val before = port.sent[DAD]!!.size
        advance(10_000)
        assertEquals(before, port.sent[DAD]!!.size)
    }

    private companion object {
        const val DAD = "AA:AA:AA:AA:AA:01"
        const val MUM = "AA:AA:AA:AA:AA:02"
        const val STRANGER = "BB:BB:BB:BB:BB:BB"
        const val WALL = 1_700_000_000_000L
    }
}
