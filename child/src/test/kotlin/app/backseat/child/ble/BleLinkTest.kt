package app.backseat.child.ble

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeBattery
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.core.video
import app.backseat.child.library.VideoFile
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.child.server.pairByHand
import app.backseat.protocol.BLE_MAX_MESSAGE_BYTES
import app.backseat.protocol.BleFraming
import app.backseat.protocol.Codec
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.HandshakeWire
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.RemoteHandshake
import app.backseat.protocol.secure.RemotePairing
import app.backseat.protocol.secure.SEAL_TAG_BYTES
import app.backseat.protocol.secure.SecureSession
import app.backseat.protocol.secure.SystemCrypto
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player's Bluetooth link, with the test as the remote: the protocol's own pairing and handshake
 * machines over [FakeBlePort], in fragments of 20 bytes (the smallest a phone can have) or larger.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BleLinkTest {

    private val port = FakeBlePort()
    private val store = FakeStore().apply { pin = "1234" }
    private val engine = FakeEngine()
    private val device = FakeDevice(volume = 5, volumeMax = 15)
    private val camera = FakeCamera()
    private val battery = FakeBattery()
    private val registry = RemoteRegistry(store, wallClock = { WALL })
    private val logs = mutableListOf<String>()
    private var asked = 0

    private lateinit var test: TestScope
    private lateinit var controller: CarController
    private lateinit var desk: PairingDesk

    private suspend fun TestScope.link(videos: List<VideoFile> = listOf(video("a"), video("b"))): BleLink {
        test = this
        controller = CarController(engine, device, store, FakeSource(videos), camera, backgroundScope, battery = battery)
        controller.refreshLibrary()
        desk = PairingDesk(registry, backgroundScope, clock = { testScheduler.currentTime })
        val link = BleLink(port, controller, registry, desk, backgroundScope, log = { logs += it }, asked = { asked++ })
        link.start()
        runCurrent()
        return link
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private val code: String get() = (desk.mode.value as PairingMode.Open).code

    /** A code that differs from [code] in its first digit. */
    private fun wrong(code: String) = ((code[0] - '0' + 1) % 10).toString() + code.substring(1)

    /** A pairing the player does not know. */
    private fun unknown() = Pairing(registry.playerId, PairingWire.newId(), SystemCrypto.random(32))

    private fun sentTo(address: String) = port.sent[address].orEmpty().size

    /**
     * One phone, playing the remote; it connects when made, as the port reports a connection first.
     * Plain messages from the player wait in order until taken; once it has a [session], every message
     * is opened as it comes (one that does not open fails the test).
     */
    private inner class Phone(val address: String, private val size: Int = 20) {
        init {
            port.sizes[address] = size
        }

        var session: SecureSession? = null
            private set

        /** Every message the player sent, as it came. */
        val raw = mutableListOf<ByteArray>()
        private val replies = mutableListOf<Reply>()
        private val plain = ArrayDeque<ByteArray>()
        private var taken = 0

        init {
            connect()
        }

        fun connect(): Phone = apply {
            port.emit(BleEvent.Connected(address))
            test.runCurrent()
        }

        fun disconnected() {
            port.emit(BleEvent.Disconnected(address))
            test.runCurrent()
        }

        fun subscribe(on: Boolean = true): Int = port.subscribe(address, on).also { test.runCurrent() }

        fun write(message: ByteArray): List<Int> = port.writeBytes(address, message, size).also { test.runCurrent() }

        fun send(request: Request): List<Int> = write(checkNotNull(session).seal(Codec.encode(request)))

        private fun look() {
            val all = port.messages(address)
            all.drop(taken).forEach { message ->
                raw += message
                val session = session
                if (session == null) {
                    plain += message
                } else {
                    val opened = checkNotNull(session.open(message)) { "a message did not open" }
                    replies += checkNotNull(Codec.decodeReply(opened)) { "not a reply" }
                }
            }
            taken = all.size
        }

        /** The next plain message from the player; fails when there is none. */
        fun next(): ByteArray {
            look()
            return plain.removeFirstOrNull() ?: throw AssertionError("nothing from the player")
        }

        fun nothingPlain(): Boolean {
            look()
            return plain.isEmpty()
        }

        val states: List<PlayerState> get() = look().let { replies.filterIsInstance<Reply.State>().map { it.state } }

        /** The opened replies that are not states. */
        val others: List<Reply> get() = look().let { replies.filterNot { it is Reply.State } }

        val all: List<Reply> get() = look().let { replies.toList() }

        /** One whole pairing exchange with [code]; the step it ended on. */
        fun pair(code: String, name: String = "Phone"): RemotePairing.Step {
            val remote = RemotePairing(code, name)
            write(remote.start())
            return finish(remote)
        }

        /** Takes the player's answers and goes on with [remote] to the end of its exchange; the step it ended on. */
        fun finish(remote: RemotePairing): RemotePairing.Step {
            repeat(MAX_PAIRING_MESSAGES) {
                when (val step = remote.receive(next())) {
                    is RemotePairing.Step.Send -> step.messages.forEach { write(it) }
                    is RemotePairing.Step.Paired -> return step.also { it.messages.forEach { m -> write(m) } }
                    is RemotePairing.Step.Failed -> return step.also { it.messages.forEach { m -> write(m) } }
                }
            }
            throw AssertionError("the exchange did not end")
        }

        /** Sends a Hello for [pairing]; what the player answered. */
        fun hello(pairing: Pairing): RemoteHandshake.Result {
            val handshake = RemoteHandshake(pairing, Channel.Ble)
            write(handshake.hello())
            return handshake.receive(next())
        }

        /** Hello and Welcome for [pairing]; Ready is not sent yet. */
        fun welcome(pairing: Pairing): RemoteHandshake.Result.Established =
            hello(pairing) as? RemoteHandshake.Result.Established ?: throw AssertionError("no Welcome")

        fun ready(established: RemoteHandshake.Result.Established) {
            session = established.session
            write(established.ready)
        }

        /** The remote gives up its session (the player ended it): what comes next is plain again. */
        fun forgetSession() {
            look()
            session = null
        }

        /** Subscribed, with a session for [pairing]. */
        fun inSession(pairing: Pairing): Phone = apply {
            subscribe()
            ready(welcome(pairing))
        }
    }

    // --- The info characteristic ---

    @Test fun infoTellsLinkProtocolPairingAndPlayer() = runTest {
        link()
        val info = checkNotNull(port.infoValue())
        assertEquals(2, info.link)
        assertEquals(3, info.protocol)
        assertFalse(info.pairing)
        assertEquals(registry.playerId, info.player)
    }

    @Test fun infoFollowsTheDesk() = runTest {
        link()
        desk.open()
        runCurrent()
        assertTrue(port.infoValue()!!.pairing)
        desk.close()
        runCurrent()
        assertFalse(port.infoValue()!!.pairing)
        assertEquals(registry.playerId, port.infoValue()!!.player)
    }

    // --- Before a session ---

    @Test fun aPhoneWithoutASessionIsSentNoState() = runTest {
        link()
        registry.pairByHand()
        val phone = Phone(DAD)
        val ids = listOf(phone.subscribe()) +
            phone.write(Codec.encode(Request.Cmd(Command.VolumeStep(1)))) +
            phone.write(Codec.encode(Request.GetLibrary)) +
            phone.write(byteArrayOf(0x7F, 1, 2, 3))
        // Every write is taken, and none of them does anything.
        ids.forEach { assertTrue(port.answered(it)) }
        advance(10_000)
        assertEquals(0, sentTo(DAD))
        assertEquals(5, controller.state.value.volume)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aPhoneIsSentNothingBeforeItSubscribes() = runTest {
        link()
        val pairing = registry.pairByHand()
        desk.open()
        val phone = Phone(DAD)
        val ids = phone.write(RemoteHandshake(pairing, Channel.Ble).hello()) + phone.write(RemotePairing(code, "Phone").start())
        ids.forEach { assertTrue(port.answered(it)) }
        advance(1_000)
        assertEquals(0, sentTo(DAD))
        // What it wrote before was dropped: nothing half begun is left behind.
        phone.subscribe()
        assertTrue(phone.pair(code) is RemotePairing.Step.Paired)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun anUnknownRemoteGetsNotPaired() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        assertEquals(RemoteHandshake.Result.NotPaired, phone.hello(unknown()))
        assertArrayEquals(byteArrayOf(HandshakeWire.NOT_PAIRED.toByte()), phone.raw.single())
        advance(10_000)
        assertTrue(phone.nothingPlain())
        assertEquals(1, phone.raw.size)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun fiveRefusalsDisconnect() = runTest {
        link()
        val known = registry.pairByHand()
        val phone = Phone(DAD)
        phone.subscribe()
        repeat(3) { assertEquals(RemoteHandshake.Result.NotPaired, phone.hello(unknown())) }
        // A Hello the player cannot read: not answered, and counted.
        phone.write(byteArrayOf(HandshakeWire.HELLO.toByte(), 1, 2, 3))
        assertTrue(phone.nothingPlain())
        assertTrue(port.disconnects.isEmpty())
        // A handshake left unfinished is the fifth.
        phone.welcome(known)
        advance(4_999)
        assertTrue(port.disconnects.isEmpty())
        advance(1)
        assertEquals(listOf(DAD), port.disconnects)
    }

    // --- With a session ---

    @Test fun aPairedRemoteGetsStateAtOnceAndOnChangeAndByHeartbeat() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        assertEquals(listOf(controller.state.value), phone.states)
        controller.handle(Command.VolumeStep(1))
        runCurrent()
        assertEquals(listOf(5, 6), phone.states.map { it.volume })
        advance(1_999)
        assertEquals(2, phone.states.size)
        advance(1)
        assertEquals(3, phone.states.size)
        advance(2_000)
        assertEquals(4, phone.states.size)
        assertEquals(controller.state.value, phone.states.last())
    }

    @Test fun aPhoneThatConnectsOrWritesIsToldAtOnceButOnlyARemoteIsASession() = runTest {
        val link = link()
        port.emit(BleEvent.Connected(MUM)) // nothing else has run yet
        assertEquals(1, asked)
        runCurrent()
        assertEquals("a stranger", 0, link.sessions.value)
        val phone = Phone(DAD).inSession(registry.pairByHand())
        assertEquals(1, link.sessions.value)
        val before = asked
        advance(10_000)
        assertEquals("the player's own messages do not count", before, asked)
        phone.disconnected()
        assertEquals(0, link.sessions.value)
        val other = registry.pairByHand()
        Phone(DAD).inSession(other)
        registry.remove(other.remoteId)
        runCurrent()
        assertEquals("removed", 0, link.sessions.value)
    }

    @Test fun aBatteryChangeIsSentLikeAnyOther() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        battery.emit(19)
        runCurrent()
        battery.emit(19, charging = true)
        runCurrent()
        assertEquals(listOf(null to false, 19 to false, 19 to true), phone.states.map { it.batteryPercent to it.charging })
    }

    @Test fun theHeartbeatCountsFromTheLastMessage() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        advance(1_500)
        phone.send(Request.Cmd(Command.VolumeStep(1))) // a state goes out at 1.5 s
        advance(1_999)
        assertEquals(2, phone.states.size)
        advance(1)
        assertEquals(3, phone.states.size)
    }

    @Test fun commandsWork() = runTest {
        link()
        val phone = Phone(DAD, size = 180).inSession(registry.pairByHand())
        phone.send(Request.Cmd(Command.VolumeStep(2))).forEach { assertTrue(port.answered(it)) }
        assertEquals(7, controller.state.value.volume)
        phone.send(Request.Cmd(Command.PlayVideo("b")))
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b", phone.states.last().videoId)
    }

    @Test fun theLibraryComesSealed() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        phone.send(Request.GetLibrary)
        assertEquals(listOf(Reply.Library(controller.library())), phone.others)
        // Nothing the player sent after Welcome reads as plain text.
        phone.raw.drop(1).forEach { assertFalse(it.decodeToString().contains("\"type\"")) }
    }

    @Test fun aThumbnailRequestIsAnsweredWithNone() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        phone.send(Request.GetThumb("a"))
        assertEquals(listOf(Reply.Thumb("a", null)), phone.others)
    }

    @Test fun aBadMessageIsAnsweredWithAnError() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        phone.write(phone.session!!.seal("""{"type":"Bogus"}""".encodeToByteArray()))
        assertEquals(listOf(Reply.Error(Reply.Error.BAD_MESSAGE)), phone.others)
        // And the link goes on.
        phone.send(Request.Cmd(Command.VolumeStep(1)))
        assertEquals(6, controller.state.value.volume)
    }

    @Test fun aLibraryOverTheLimitIsAnsweredWithTooLarge() = runTest {
        // About 300 bytes a video: well over 128 KB.
        link(videos = List(600) { video("v$it-" + "x".repeat(150)) })
        val phone = Phone(DAD, size = 512).inSession(registry.pairByHand())
        phone.send(Request.GetLibrary)
        assertTrue(Codec.encode(Reply.Library(controller.library())).size + SEAL_TAG_BYTES > BLE_MAX_MESSAGE_BYTES)
        assertEquals(listOf(Reply.Error(Reply.Error.TOO_LARGE)), phone.others)
        // And the link goes on, in step.
        controller.handle(Command.VolumeStep(1))
        runCurrent()
        assertEquals(6, phone.states.last().volume)
    }

    @Test fun aMessageOverTheLimitEndsASession() = runTest {
        link()
        val phone = Phone(DAD, size = 512).inSession(registry.pairByHand())
        val sentBefore = sentTo(DAD)
        phone.write(ByteArray(BLE_MAX_MESSAGE_BYTES + 1))
        assertEquals(listOf(DAD), port.disconnects)
        advance(10_000)
        assertEquals(sentBefore, sentTo(DAD))
    }

    @Test fun severalRemotesSeeTheSameStateAndTheLastCommandWins() = runTest {
        link()
        val dad = Phone(DAD).inSession(registry.pairByHand())
        val mum = Phone(MUM, size = 180).inSession(registry.pairByHand())
        dad.send(Request.Cmd(Command.PlayVideo("a")))
        mum.send(Request.Cmd(Command.PlayVideo("b")))
        assertEquals("b", controller.state.value.videoId)
        assertEquals(controller.state.value, dad.states.last())
        assertEquals(controller.state.value, mum.states.last())
    }

    @Test fun aRemoteInSessionDuringSleepLeavesTheCameraOff() = runTest {
        link()
        controller.handle(Command.SetSleep(true))
        controller.handle(Command.SetCamera(false))
        runCurrent()
        assertTrue(controller.state.value.sleeping)
        assertFalse(controller.state.value.cameraOn)
        Phone(DAD).inSession(registry.pairByHand())
        // It cannot show the picture, so nothing is switched on for it.
        assertFalse(controller.state.value.cameraOn)
        assertEquals(0, controller.cameraWatchers.count)
    }

    // --- Pairing ---

    @Test fun pairingOverBluetoothAddsTheRemoteAndTheSameConnectionThenGetsState() = runTest {
        link()
        for ((address, size) in listOf(DAD to 20, MUM to 180)) {
            desk.open()
            runCurrent()
            val code = code
            val phone = Phone(address, size)
            phone.subscribe()
            val step = phone.pair(code, name = "Phone $size") as RemotePairing.Step.Paired
            assertEquals(registry.playerId, step.pairing.playerId)
            val added = registry.remotes.value.last()
            assertEquals(step.pairing.remoteId, added.id)
            assertEquals("Phone $size", added.name)
            assertEquals(PairingMode.Closed, desk.mode.value)
            assertFalse(port.infoValue()!!.pairing)
            phone.ready(phone.welcome(step.pairing))
            assertEquals(listOf(controller.state.value), phone.states)
            assertTrue(logs.none { code in it })
        }
        assertEquals(2, registry.remotes.value.size)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aWrongCodeOverBluetoothCostsTheCode() = runTest {
        link()
        desk.open()
        val code = code
        val phone = Phone(DAD, size = 180)
        phone.subscribe()
        val step = phone.pair(wrong(code)) as RemotePairing.Step.Failed
        assertEquals(PairingFailure.NoMatch, step.reason)
        val now = desk.mode.value as PairingMode.Open
        assertNotEquals(code, now.code)
        assertTrue(now.lastFailed)
        assertTrue(registry.remotes.value.isEmpty())
        // The connection stays: the right code pairs on it.
        assertTrue(phone.pair(now.code) is RemotePairing.Step.Paired)
    }

    @Test fun pairingIsRefusedWhileClosed() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        phone.write(RemotePairing("123456", "Phone").start())
        assertArrayEquals(PairingWire.failed(PairingFailure.Closed), phone.next())
        assertTrue(registry.remotes.value.isEmpty())
        // The connection stays: a paired remote goes on to its session on it.
        assertTrue(port.disconnects.isEmpty())
        phone.ready(phone.welcome(registry.pairByHand()))
        assertEquals(1, phone.states.size)
    }

    @Test fun pairingIsRefusedAsBusyWhileAnotherPhonePairs() = runTest {
        link()
        desk.open()
        val code = code
        val dad = Phone(DAD)
        dad.subscribe()
        val dadPairing = RemotePairing(code, "Dad")
        dad.write(dadPairing.start())
        val playerKey = dad.next()
        val mum = Phone(MUM)
        mum.subscribe()
        mum.write(RemotePairing(code, "Mum").start())
        assertArrayEquals(PairingWire.failed(PairingFailure.Busy), mum.next())
        // Dad's exchange goes on, with the same code.
        assertTrue(dadPairing.receive(playerKey) is RemotePairing.Step.Send)
        assertEquals(code, this@BleLinkTest.code)
    }

    @Test fun aSecondRemoteKeyStartsTheExchangeAgain() = runTest {
        link()
        desk.open()
        val phone = Phone(DAD)
        phone.subscribe()
        phone.write(RemotePairing(code, "Phone").start())
        phone.next()
        // The remote started over (it lost its place): not busy with itself.
        assertTrue(phone.pair(code) is RemotePairing.Step.Paired)
    }

    @Test fun aPhoneThatDisconnectsInTheMiddleOfPairingEndsTheExchange() = runTest {
        link()
        desk.open()
        val code = code
        val dad = Phone(DAD)
        dad.subscribe()
        val remote = RemotePairing(code, "Dad")
        dad.write(remote.start())
        val commit = remote.receive(dad.next()) as RemotePairing.Step.Send
        commit.messages.forEach { dad.write(it) }
        dad.next() // the player's first commitment and nonce: the code is in play
        dad.disconnected()
        // Ended at once, not after the desk's 5 s: the code is spent and another phone may pair.
        val now = desk.mode.value as PairingMode.Open
        assertNotEquals(code, now.code)
        assertTrue(now.lastFailed)
        val mum = Phone(MUM)
        mum.subscribe()
        assertTrue(mum.pair(now.code) is RemotePairing.Step.Paired)
    }

    // --- The handshake ---

    @Test fun aWrongReadyDisconnects() = runTest {
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD)
        phone.subscribe()
        phone.welcome(pairing)
        // Sealed with another session's keys: it does not open.
        val other = RemoteHandshake(pairing, Channel.Ble)
        other.hello()
        val forged = other.receive(byteArrayOf(HandshakeWire.WELCOME.toByte()) + ByteArray(32)) as RemoteHandshake.Result.Established
        val sentBefore = sentTo(DAD)
        phone.write(forged.ready).forEach { assertTrue(port.answered(it)) }
        assertEquals(listOf(DAD), port.disconnects)
        advance(10_000)
        assertEquals(sentBefore, sentTo(DAD))
    }

    @Test fun aTamperedMessageDisconnects() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        val sealed = phone.session!!.seal(Codec.encode(Request.Cmd(Command.VolumeStep(1))))
        sealed[0] = (sealed[0].toInt() xor 1).toByte()
        val sentBefore = sentTo(DAD)
        phone.write(sealed)
        assertEquals(listOf(DAD), port.disconnects)
        assertEquals(5, controller.state.value.volume)
        advance(10_000)
        assertEquals(sentBefore, sentTo(DAD)) // not even an error
    }

    @Test fun aHandshakeLeftUnfinishedCanBeStartedAgain() = runTest {
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD)
        phone.subscribe()
        phone.welcome(pairing)
        advance(5_000)
        phone.ready(phone.welcome(pairing))
        assertEquals(listOf(controller.state.value), phone.states)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aSecondHelloIsTakenAsAWrongReady() = runTest {
        // The message after Welcome is Ready, whatever it is: a second Hello does not start over.
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD)
        phone.subscribe()
        val first = phone.welcome(pairing)
        val sentBefore = sentTo(DAD)
        phone.write(RemoteHandshake(pairing, Channel.Ble).hello())
        assertEquals(listOf(DAD), port.disconnects)
        // The first handshake's Ready makes nothing either.
        phone.write(first.ready)
        advance(10_000)
        assertEquals(sentBefore, sentTo(DAD))
    }

    @Test fun aRemoteKeyDuringAHandshakeIsTakenAsAWrongReady() = runTest {
        link()
        desk.open()
        val phone = Phone(DAD)
        phone.subscribe()
        phone.welcome(registry.pairByHand())
        val sentBefore = sentTo(DAD)
        phone.write(RemotePairing(code, "Phone").start())
        assertEquals(listOf(DAD), port.disconnects)
        advance(1_000)
        assertEquals(sentBefore, sentTo(DAD))
        assertNotNull("no exchange was begun", desk.begin())
    }

    @Test fun aSealedLookingMessageWithoutAHelloIsIgnored() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        // Neither a pairing nor a handshake type: ignored, and not counted as a refusal.
        repeat(6) { phone.write(byteArrayOf(0x20) + SystemCrypto.random(40)) }
        advance(10_000)
        assertEquals(0, sentTo(DAD))
        assertTrue(port.disconnects.isEmpty())
        repeat(4) { assertEquals(RemoteHandshake.Result.NotPaired, phone.hello(unknown())) }
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aReplayedMessageDisconnects() = runTest {
        link()
        val phone = Phone(DAD).inSession(registry.pairByHand())
        val sealed = phone.session!!.seal(Codec.encode(Request.Cmd(Command.VolumeStep(1))))
        phone.write(sealed)
        assertEquals(6, controller.state.value.volume)
        val sentBefore = sentTo(DAD)
        phone.write(sealed)
        assertEquals(listOf(DAD), port.disconnects)
        assertEquals(6, controller.state.value.volume)
        advance(10_000)
        assertEquals(sentBefore, sentTo(DAD))
    }

    @Test fun aReadyAfterItsHandshakeWasForgottenMakesNoSession() = runTest {
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD)
        phone.subscribe()
        val late = phone.welcome(pairing)
        advance(5_000)
        val sentBefore = sentTo(DAD)
        phone.write(late.ready)
        advance(10_000)
        // Taken by its first byte, as any message before a session: at most a pairing answer, never a state.
        assertTrue(port.messages(DAD).drop(1).all { PairingWire.isPairing(it) })
        assertTrue(sentTo(DAD) - sentBefore <= 1)
        assertTrue(port.disconnects.isEmpty())
    }

    // --- Removing remotes, and the number of phones ---

    @Test fun aRemovedRemoteIsDisconnectedAtOnce() = runTest {
        link()
        val dadPairing = registry.pairByHand()
        val mumPairing = registry.pairByHand()
        val dad = Phone(DAD).inSession(dadPairing)
        val mum = Phone(MUM).inSession(mumPairing)
        val sentBefore = sentTo(DAD)
        registry.remove(dadPairing.remoteId)
        runCurrent()
        assertEquals(listOf(DAD), port.disconnects)
        dad.send(Request.Cmd(Command.VolumeStep(1)))
        assertEquals(5, controller.state.value.volume)
        advance(10_000)
        assertEquals(sentBefore, sentTo(DAD))
        // The other one goes on.
        mum.send(Request.Cmd(Command.VolumeStep(1)))
        assertEquals(6, mum.states.last().volume)
    }

    @Test fun aRemotePairedAgainWithANewKeyIsDisconnected() = runTest {
        link()
        val pairing = registry.pairByHand()
        Phone(DAD).inSession(pairing)
        registry.add(pairing.remoteId, "Again", SystemCrypto.random(32))
        runCurrent()
        assertEquals(listOf(DAD), port.disconnects)
    }

    @Test fun aRemoteRemovedDuringItsHandshakeGetsNoSession() = runTest {
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(pairing)
        registry.remove(pairing.remoteId)
        runCurrent()
        val sentBefore = sentTo(DAD)
        phone.ready(established)
        assertEquals(listOf(DAD), port.disconnects)
        assertEquals(sentBefore, sentTo(DAD))
    }

    @Test fun aFifthPhoneWithoutASessionPushesOutTheOldest() = runTest {
        link()
        val paired = Phone(MUM).inSession(registry.pairByHand()) // has a session: not counted
        val phones = (1..5).map { Phone("CC:CC:CC:CC:CC:0$it") }
        assertEquals(listOf(phones[0].address), port.disconnects)
        Phone("CC:CC:CC:CC:CC:06")
        assertEquals(listOf(phones[0].address, phones[1].address), port.disconnects)
        paired.send(Request.Cmd(Command.VolumeStep(1)))
        assertEquals(6, paired.states.last().volume)
    }

    @Test fun makingRoomKeepsAPhoneThatIsPairing() = runTest {
        link()
        desk.open()
        val code = code
        val dad = Phone(DAD) // the oldest phone without a session
        dad.subscribe()
        val remote = RemotePairing(code, "Dad")
        dad.write(remote.start())
        (remote.receive(dad.next()) as RemotePairing.Step.Send).messages.forEach { dad.write(it) }
        // The player has revealed: losing the exchange now would cost the code.
        // A stranger that sent a Hello with a made-up id got NotPaired, and waits for nothing.
        val strangers = mutableListOf(Phone("CC:CC:CC:CC:CC:01"))
        strangers[0].subscribe()
        assertEquals(RemoteHandshake.Result.NotPaired, strangers[0].hello(unknown()))
        strangers += (2..5).map { Phone("CC:CC:CC:CC:CC:0$it") }
        assertEquals(listOf(strangers[0].address, strangers[1].address), port.disconnects)
        assertEquals(code, this@BleLinkTest.code)
        assertTrue(dad.finish(remote) is RemotePairing.Step.Paired)
    }

    @Test fun makingRoomKeepsAPhoneInItsHandshake() = runTest {
        link()
        val dad = Phone(DAD) // the oldest phone without a session
        dad.subscribe()
        val established = dad.welcome(registry.pairByHand())
        val strangers = (1..4).map { Phone("CC:CC:CC:CC:CC:0$it") }
        assertEquals(listOf(strangers[0].address), port.disconnects)
        dad.ready(established)
        assertEquals(listOf(controller.state.value), dad.states)
    }

    @Test fun whatADisconnectedPhoneStillWritesMakesNoRoom() = runTest {
        link()
        val pairing = registry.pairByHand()
        val dad = Phone(DAD).inSession(pairing)
        (1..4).forEach { Phone("CC:CC:CC:CC:CC:0$it") } // as many waiting phones as there may be
        registry.remove(pairing.remoteId)
        runCurrent()
        assertEquals(listOf(DAD), port.disconnects)
        val sentBefore = sentTo(DAD)
        // What it sends before the connection is really gone is refused, and makes no new phone.
        val ids = listOf(dad.subscribe()) + dad.write(RemoteHandshake(pairing, Channel.Ble).hello())
        ids.forEach { assertTrue(port.refused(it)) }
        // Likewise for an address the port never reported connected.
        val strangerIds = listOf(port.subscribe(STRANGER)) + port.writeBytes(STRANGER, RemoteHandshake(unknown(), Channel.Ble).hello())
        runCurrent()
        strangerIds.forEach { assertTrue(port.refused(it)) }
        advance(1_000)
        assertEquals(listOf(DAD), port.disconnects)
        assertEquals(sentBefore, sentTo(DAD))
        assertEquals(0, sentTo(STRANGER))
    }

    // --- A phone the player let go ---

    /** What [phone] writes now, a subscription and a pairing start, is refused, does nothing and is sent nothing. */
    private fun TestScope.assertLetGo(phone: Phone) {
        val disconnects = port.disconnects.toList()
        val sentBefore = sentTo(phone.address)
        desk.open()
        runCurrent()
        val ids = listOf(phone.subscribe()) + phone.write(RemotePairing(code, "Phone").start()) +
            phone.write(RemoteHandshake(unknown(), Channel.Ble).hello())
        ids.forEach { assertTrue("request $it: ${port.answers}", port.refused(it)) }
        advance(10_000)
        assertEquals(sentBefore, sentTo(phone.address))
        assertEquals(disconnects, port.disconnects)
        assertTrue(desk.mode.value is PairingMode.Open) // no exchange began, so nothing was spent
        // The info is still read by anyone: the port answers it by itself.
        assertEquals(registry.playerId, port.infoValue()?.player)
        desk.close()
        runCurrent()
    }

    @Test fun aPhonePushedOutGetsAnErrorForWhatItStillWrites() = runTest {
        link()
        val phones = (1..5).map { Phone("CC:CC:CC:CC:CC:0$it") }
        assertEquals(listOf(phones[0].address), port.disconnects)
        assertLetGo(phones[0])
        // The others are still answered with success.
        assertTrue(port.answered(phones[1].subscribe()))
    }

    @Test fun aPhoneDisconnectedAfterFiveRefusalsGetsAnErrorForWhatItStillWrites() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        repeat(4) { assertEquals(RemoteHandshake.Result.NotPaired, phone.hello(unknown())) }
        phone.write(RemoteHandshake(unknown(), Channel.Ble).hello())
        assertEquals(listOf(DAD), port.disconnects)
        assertLetGo(phone)
    }

    @Test fun aRemovedRemoteGetsAnErrorForWhatItStillWrites() = runTest {
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD).inSession(pairing)
        registry.remove(pairing.remoteId)
        runCurrent()
        assertEquals(listOf(DAD), port.disconnects)
        phone.forgetSession()
        assertLetGo(phone)
    }

    @Test fun aPhoneNeverSeenConnectingGetsAnError() = runTest {
        link()
        val ids = listOf(port.subscribe(STRANGER)) + port.writeBytes(STRANGER, RemotePairing("123456", "Phone").start())
        runCurrent()
        ids.forEach { assertTrue(port.refused(it)) }
        advance(1_000)
        assertEquals(0, sentTo(STRANGER))
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aPhoneThatConnectsAgainIsAnsweredAgain() = runTest {
        link()
        val phones = (1..5).map { Phone("CC:CC:CC:CC:CC:0$it") }
        val pushedOut = phones[0]
        assertTrue(port.refused(pushedOut.subscribe()))
        // It really left, and came back: a new connection, served as any other.
        pushedOut.disconnected()
        phones[1].disconnected()
        pushedOut.connect()
        assertTrue(port.answered(pushedOut.subscribe()))
        assertEquals(RemoteHandshake.Result.NotPaired, pushedOut.hello(unknown()))
    }

    // --- Sending ---

    @Test fun theFirstStateComesAfterAQueueOfPairingAnswers() = runTest {
        link()
        val phone = Phone(DAD, size = 64) // Welcome is one fragment, seen as soon as it is handed over
        phone.subscribe()
        port.autoAck = false
        // Eight pairing answers wait (pairing mode is closed): one under way, seven queued, then Welcome.
        repeat(8) { phone.write(RemotePairing("123456", "Phone").start()) }
        val handshake = RemoteHandshake(registry.pairByHand(), Channel.Ble)
        phone.write(handshake.hello())
        repeat(MAX_FRAGMENTS) {
            if (port.messages(DAD).size < 9) {
                port.ack(DAD)
                runCurrent()
            }
        }
        repeat(8) { assertArrayEquals(PairingWire.failed(PairingFailure.Closed), phone.next()) }
        // Ready goes while Welcome's notification is still unconfirmed.
        phone.ready(handshake.receive(phone.next()) as RemoteHandshake.Result.Established)
        port.autoAck = true
        port.ack(DAD)
        runCurrent()
        assertEquals(listOf(controller.state.value), phone.states)
    }

    @Test fun eachFragmentWaitsForTheLastOneToBeSent() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        port.autoAck = false
        val before = sentTo(DAD)
        phone.ready(established)
        assertEquals(before + 1, sentTo(DAD))
        runCurrent()
        assertEquals(before + 1, sentTo(DAD)) // nothing more until the first one is out
        repeat(3) {
            port.ack(DAD)
            runCurrent()
        }
        assertEquals(before + 4, sentTo(DAD))
        assertFalse(port.overlapped)
    }

    @Test fun fragmentsAreAsLargeAsThePhoneTakes() = runTest {
        link()
        val phone = Phone(DAD, size = 182)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        val before = sentTo(DAD)
        phone.ready(established)
        val fragments = port.sent[DAD]!!.drop(before)
        assertTrue(fragments.all { it.size <= 182 })
        assertEquals(182, fragments.first().size)
        assertEquals(1, phone.states.size)
    }

    @Test fun aSlowLinkGetsTheNewestStateNotABacklog() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        port.autoAck = false
        phone.ready(established)
        // While the first state is still going out, the volume changes five times.
        repeat(5) { controller.handle(Command.VolumeStep(1)) }
        runCurrent()
        repeat(MAX_FRAGMENTS) {
            if (port.inFlight(DAD) && phone.states.size < 2) {
                port.ack(DAD)
                runCurrent()
            }
        }
        assertEquals(listOf(5, 10), phone.states.map { it.volume })
    }

    @Test fun messagesNeverInterleave() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        port.autoAck = false
        phone.ready(established)
        // A library request and a state change arrive while the first state is part-way out.
        port.ack(DAD)
        runCurrent()
        phone.send(Request.GetLibrary)
        phone.send(Request.Cmd(Command.VolumeStep(1)))
        repeat(MAX_FRAGMENTS) {
            if (port.inFlight(DAD)) {
                port.ack(DAD)
                runCurrent()
            }
        }
        assertFalse(port.inFlight(DAD))
        val replies = phone.all // fails on any interleaving, and on anything out of step
        assertEquals(3, replies.size)
        assertTrue(replies[0] is Reply.State)
        assertTrue(replies[1] is Reply.Library) // the answer goes before the next state
        assertEquals(6, (replies[2] as Reply.State).state.volume)
    }

    @Test fun oneSlowRemoteDoesNotHoldUpAnother() = runTest {
        link()
        val dad = Phone(DAD)
        dad.subscribe()
        val established = dad.welcome(registry.pairByHand())
        port.autoAck = false
        dad.ready(established) // its state is never acknowledged
        port.autoAck = true
        val mum = Phone(MUM).inSession(registry.pairByHand())
        mum.send(Request.Cmd(Command.VolumeStep(1)))
        assertEquals(listOf(5, 6), mum.states.map { it.volume })
    }

    @Test fun aRefusedNotificationIsTriedAgain() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        port.acceptNotify = false
        phone.ready(established)
        advance(100)
        port.acceptNotify = true
        advance(1_000)
        assertEquals(1, phone.states.size)
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aFailedNotificationIsTriedAgain() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        port.autoAck = false
        phone.ready(established)
        port.ack(DAD, ok = false)
        runCurrent()
        port.autoAck = true // the retry, 100 ms later, and the rest are acknowledged at once
        advance(1_000)
        // The same sealed message went again: it opens, in step.
        assertEquals(1, phone.states.size)
        controller.handle(Command.VolumeStep(1))
        runCurrent()
        assertEquals(listOf(5, 6), phone.states.map { it.volume })
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aRemoteThatCannotBeSentToIsDisconnected() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        port.acceptNotify = false
        val before = sentTo(DAD)
        phone.ready(established)
        advance(10_000)
        assertEquals(listOf(DAD), port.disconnects)
        // Its session is over: nothing more is tried.
        port.acceptNotify = true
        advance(10_000)
        assertEquals(before, sentTo(DAD))
    }

    @Test fun aNotificationNeverConfirmedDisconnects() = runTest {
        link()
        val phone = Phone(DAD)
        phone.subscribe()
        val established = phone.welcome(registry.pairByHand())
        port.autoAck = false
        phone.ready(established)
        advance(4_999)
        assertTrue(port.disconnects.isEmpty())
        advance(1)
        assertEquals(listOf(DAD), port.disconnects)
    }

    // --- The end of a session ---

    @Test fun unsubscribingEndsTheSession() = runTest {
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD).inSession(pairing)
        assertTrue(port.answered(phone.subscribe(on = false)))
        val before = sentTo(DAD)
        phone.send(Request.Cmd(Command.VolumeStep(1)))
        advance(10_000)
        assertEquals(before, sentTo(DAD))
        assertEquals(5, controller.state.value.volume)
        // Subscribed again, it starts over with a new session and the full state.
        phone.forgetSession()
        phone.inSession(pairing)
        assertEquals(listOf(controller.state.value), phone.states.drop(1))
        assertTrue(port.disconnects.isEmpty())
    }

    @Test fun aDisconnectEndsTheSessionAndForgetsAHalfMessage() = runTest {
        link()
        val pairing = registry.pairByHand()
        val phone = Phone(DAD).inSession(pairing)
        val fragments = BleFraming.split(phone.session!!.seal(Codec.encode(Request.Cmd(Command.VolumeStep(1)))), 20)
        port.writeFragment(DAD, fragments[0])
        phone.disconnected()
        val before = sentTo(DAD)
        advance(10_000)
        assertEquals(before, sentTo(DAD))
        // The rest of the half message, after reconnecting, completes nothing.
        phone.connect()
        fragments.drop(1).forEach { port.writeFragment(DAD, it) }
        runCurrent()
        assertEquals(5, controller.state.value.volume)
    }

    @Test fun bluetoothGoingAwayEndsEverything() = runTest {
        link()
        desk.open()
        val code = code
        val dad = Phone(DAD).inSession(registry.pairByHand())
        val mum = Phone(MUM)
        mum.subscribe()
        val remote = RemotePairing(code, "Mum")
        mum.write(remote.start())
        (remote.receive(mum.next()) as RemotePairing.Step.Send).messages.forEach { mum.write(it) }
        mum.next() // the code is in play
        port.emit(BleEvent.Stopped)
        runCurrent()
        // The exchange ended (and spent the code), and nothing more is sent.
        assertNotEquals(code, (desk.mode.value as PairingMode.Open).code)
        val before = sentTo(DAD)
        advance(10_000)
        assertEquals(before, sentTo(DAD))
        assertEquals(1, dad.states.size) // the state sent at once, no heartbeat after
    }

    @Test fun stopStopsThePortAndEveryone() = runTest {
        val link = link()
        desk.open()
        val dad = Phone(DAD).inSession(registry.pairByHand())
        val mum = Phone(MUM)
        mum.subscribe()
        mum.write(RemotePairing(code, "Mum").start())
        mum.next()
        assertEquals(1, port.started)
        link.stop()
        runCurrent()
        assertEquals(1, port.stopped)
        // The exchange was ended: the desk takes another.
        assertNotNull(desk.begin())
        val before = sentTo(DAD)
        advance(10_000)
        assertEquals(before, sentTo(DAD))
        assertEquals(1, dad.states.size)
    }

    private companion object {
        const val DAD = "AA:AA:AA:AA:AA:01"
        const val MUM = "AA:AA:AA:AA:AA:02"
        const val STRANGER = "BB:BB:BB:BB:BB:BB"
        const val WALL = 1_700_000_000_000L

        /** More than a whole exchange takes: a bound on the loop, not a limit of the protocol. */
        const val MAX_PAIRING_MESSAGES = 40

        /** A bound on acknowledging loops: more fragments than any message in these tests has. */
        const val MAX_FRAGMENTS = 500
    }
}
