package app.backseat.remote.net

import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.remote.library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecureLinkTest {
    /** A player that knows this remote, and one control connection to it. */
    private class Rig(scope: TestScope) {
        val player = FakePlayer(scope.backgroundScope)
        val pairing = Pairing(player.playerId, PairingWire.newId(), Random.nextBytes(32)).also { player.remotes[it.remoteId] = it.key }
        val pipe = player.controlPipe()
        lateinit var link: SecureLink
        val received = mutableListOf<Reply>()
        var ended = false

        suspend fun open() {
            link = SecureLink(pipe, pipe.handshake(pairing, Channel.Control))
        }

        fun collect(scope: TestScope) = scope.backgroundScope.launch {
            link.messages.collect { received += it }
            ended = true
        }
    }

    private suspend fun TestScope.connected(): Rig = Rig(this).apply {
        open()
        collect(this@connected)
        runCurrent()
    }

    // Pairing

    @Test fun pairsWithTheRightCode() = runTest {
        val player = FakePlayer(backgroundScope, code = "042917")
        val pipe = player.pairingPipe()

        val outcome = assertIs<PairOutcome.Paired>(pipe.pair("042917", "Dad's phone"))
        runCurrent()

        val kept = player.paired.single()
        assertEquals(player.playerId, outcome.pairing.playerId)
        assertEquals(kept.remoteId, outcome.pairing.remoteId)
        assertContentEquals(kept.key, outcome.pairing.key)
        assertEquals("Dad's phone", kept.name) // the closing message went out
        assertFalse(pipe.closed)
    }

    @Test fun aWrongCodeIsWrongCode() = runTest {
        val player = FakePlayer(backgroundScope, code = "123456")

        assertEquals(PairOutcome.WrongCode, player.pairingPipe().pair("123450", "Phone"))
        runCurrent()
        assertEquals(listOf(PairingFailure.NoMatch), player.failures) // told, so the player need not wait
        assertTrue(player.remotes.isEmpty())

        player.refusal = PairingFailure.NoMatch
        assertEquals(PairOutcome.WrongCode, player.pairingPipe().pair("123456", "Phone"))
    }

    @Test fun aClosedPlayerIsClosed() = runTest {
        val player = FakePlayer(backgroundScope).apply { refusal = PairingFailure.Closed }
        assertEquals(PairOutcome.Closed, player.pairingPipe().pair("123456", "Phone"))
    }

    @Test fun aBusyPlayerIsFailed() = runTest {
        val player = FakePlayer(backgroundScope).apply { refusal = PairingFailure.Busy }
        assertEquals(PairOutcome.Failed, player.pairingPipe().pair("123456", "Phone"))
    }

    @Test fun aPlayerThatStopsAnsweringIsFailedAfterTheTimeoutAndThePipeClosed() = runTest {
        val player = FakePlayer(backgroundScope).apply { afterKey = FakePlayer.AfterKey.FallSilent }
        val pipe = player.pairingPipe()
        val outcome = async { pipe.pair("123456", "Phone") }
        advanceTimeBy(4_999)
        assertFalse(outcome.isCompleted)
        assertFalse(pipe.closed)
        advanceTimeBy(2)
        assertEquals(PairOutcome.Failed, outcome.await())
        assertTrue(pipe.closed) // silence: this connection is no use any more
    }

    @Test fun aFailedFromThePlayerLeavesThePipeOpen() = runTest {
        val player = FakePlayer(backgroundScope).apply { refusal = PairingFailure.Busy }
        val pipe = player.pairingPipe()
        assertEquals(PairOutcome.Failed, pipe.pair("123456", "Phone"))
        assertFalse(pipe.closed)
    }

    @Test fun aPlayerThatHangsUpIsFailed() = runTest {
        val player = FakePlayer(backgroundScope).apply { afterKey = FakePlayer.AfterKey.HangUp }
        assertEquals(PairOutcome.Failed, player.pairingPipe().pair("123456", "Phone"))
        assertEquals(0, currentTime)
    }

    @Test fun aClosingMessageThatCannotBeSentIsFailed() = runTest {
        val player = FakePlayer(backgroundScope)
        val pipe = player.pairingPipe()
        pipe.beforeSend = { it[0].toInt() != 0x07 } // RemoteClosing

        assertEquals(PairOutcome.Failed, pipe.pair("123456", "Phone"))
        runCurrent()

        assertTrue(player.paired.isEmpty())
    }

    @Test fun aBadMessageIsFailedAndTheRemoteSaysSo() = runTest {
        val pipe = MemoryPipe()
        val answers = async {
            pipe.fromRemote.receive()
            pipe.toRemote(byteArrayOf(0x02, 1, 2, 3))
            pipe.fromRemote.receive()
        }
        assertEquals(PairOutcome.Failed, pipe.pair("123456", "Phone"))
        assertContentEquals(PairingWire.failed(PairingFailure.BadMessage), answers.await())
    }

    // Handshake

    @Test fun handshakeThenStatesArrive() = runTest {
        val r = connected()
        assertEquals(listOf<Reply>(Reply.State(PlayerState(volume = 5))), r.received)

        r.player.push(PlayerState(volume = 6))
        runCurrent()

        assertEquals(listOf<Reply>(Reply.State(PlayerState(volume = 5)), Reply.State(PlayerState(volume = 6))), r.received)
        assertFalse(r.ended)
    }

    @Test fun anUnknownRemoteThrowsNotPaired() = runTest {
        val player = FakePlayer(backgroundScope)
        val stranger = Pairing(player.playerId, PairingWire.newId(), Random.nextBytes(32))
        assertFailsWith<NotPairedException> { player.controlPipe().handshake(stranger, Channel.Control) }
    }

    @Test fun aHandshakeWithNoAnswerFailsAfterTheTimeout() = runTest {
        val pipe = MemoryPipe() // nobody at the other end
        val pairing = Pairing(PairingWire.newId(), PairingWire.newId(), Random.nextBytes(32))
        assertFailsWith<IllegalStateException> { pipe.handshake(pairing, Channel.Control) }
        assertEquals(5_000, currentTime)
    }

    // The session

    @Test fun commandsReachThePlayerInOrder() = runTest {
        val r = connected()
        val commands = listOf(Command.Play, Command.VolumeStep(1), Command.SeekBy(-10_000), Command.PlayVideo("v1"))

        for (c in commands) launch { r.link.send(c) }
        runCurrent()

        assertEquals(commands, r.player.commands)
    }

    @Test fun sendersOnManyThreadsStayInStep() = runTest {
        val r = connected()

        // Sealing numbers the messages: one sealed but sent after a later one would not open at the player.
        withContext(Dispatchers.Default) {
            repeat(500) { launch { r.link.send(Command.VolumeStep(it)) } }
        }
        runCurrent()

        assertFalse(r.pipe.closed)
        assertEquals((0 until 500).toSet(), r.player.commands.map { (it as Command.VolumeStep).delta }.toSet())
        assertEquals(500, r.player.commands.size)
    }

    @Test fun libraryIsAskedAndAnswered() = runTest {
        val r = connected()
        r.player.library = library(7)

        assertEquals(library(7), r.link.library())

        assertEquals(listOf<Request>(Request.GetLibrary), r.player.requests)
        assertEquals(listOf<Reply>(Reply.State(PlayerState(volume = 5))), r.received) // the reply is not a message
    }

    @Test fun thumbnailIsAskedAndAnswered() = runTest {
        val r = connected()
        val picture = byteArrayOf(-1, -40, -1, 1, 2, 3)
        r.player.thumbs = mapOf("v1" to picture)

        assertContentEquals(picture, r.link.thumb("v1"))

        assertEquals(listOf<Request>(Request.GetThumb("v1")), r.player.requests)
        assertEquals(listOf<Reply>(Reply.State(PlayerState(volume = 5))), r.received)
    }

    @Test fun aMissingThumbnailIsNull() = runTest {
        val r = connected()

        assertNull(r.link.thumb("v2"))

        assertEquals(listOf<Request>(Request.GetThumb("v2")), r.player.requests)
        assertEquals(0, currentTime) // answered, not timed out
    }

    @Test fun aLibraryThatIsTooLargeIsNull() = runTest {
        val r = connected()
        r.player.library = null

        assertNull(r.link.library())
        runCurrent()

        assertEquals(0, currentTime)
        assertFalse(r.ended)
        assertEquals(Reply.Error(Reply.Error.TOO_LARGE), r.received.last())
    }

    @Test fun aLibraryThatNeverComesIsNullAfterTheTimeout() = runTest {
        val r = connected()
        r.player.holdLibrary = true

        val library = async { r.link.library() }
        advanceTimeBy(89_999)
        assertFalse(library.isCompleted)
        advanceTimeBy(2)

        assertNull(library.await())
        assertFalse(r.ended)
    }

    @Test fun aSendCancelledPartWayEndsTheLink() = runTest {
        val r = connected()
        r.pipe.beforeSend = { awaitCancellation() }

        val sender = launch { r.link.send(Command.Play) }
        runCurrent()
        sender.cancel()
        runCurrent()

        assertTrue(r.pipe.closed)
        assertTrue(r.ended)
        assertNull(r.link.library())
    }

    @Test fun aSendThatThrowsEndsTheLink() = runTest {
        val r = connected()
        r.pipe.beforeSend = { throw IllegalStateException("broken pipe") }

        assertFailsWith<IllegalStateException> { r.link.send(Command.Play) }
        runCurrent()

        assertTrue(r.pipe.closed)
        assertTrue(r.ended)
    }

    @Test fun aSecondCollectionFailsAndLeavesTheFirstRunning() = runTest {
        val r = connected()

        assertFailsWith<IllegalStateException> { r.link.messages.collect { } }
        r.player.push(PlayerState(volume = 6))
        runCurrent()

        assertFalse(r.pipe.closed)
        assertFalse(r.ended)
        assertEquals(listOf<Reply>(Reply.State(PlayerState(volume = 5)), Reply.State(PlayerState(volume = 6))), r.received)
    }

    @Test fun aMessageThatDoesNotOpenEndsTheLink() = runTest {
        val r = connected()
        r.player.holdThumbs = true
        val thumb = async { r.link.thumb("v1") }
        runCurrent()
        val heard = r.player.received.size

        r.player.sendUnopenable()
        r.player.push(PlayerState(volume = 6)) // too late: the link is over
        runCurrent()

        assertTrue(r.ended)
        assertTrue(r.pipe.closed)
        assertEquals(listOf<Reply>(Reply.State(PlayerState(volume = 5))), r.received)
        assertNull(thumb.await())
        assertEquals(0, currentTime) // ended, not timed out
        assertEquals(heard, r.player.received.size) // never answered
    }

    @Test fun cancellingTheCollectorClosesThePipe() = runTest {
        val r = Rig(this)
        r.open()
        val collector = r.collect(this)
        runCurrent()
        assertFalse(r.pipe.closed)

        collector.cancel()
        runCurrent()

        assertTrue(r.pipe.closed)
        assertNull(r.link.library())
        assertEquals(0, currentTime)
    }

    @Test fun anUnansweredThumbnailIsNullAfterTheTimeout() = runTest {
        val r = connected()
        r.player.holdThumbs = true

        val thumb = async { r.link.thumb("v1") }
        advanceTimeBy(4_999)
        assertFalse(thumb.isCompleted)
        advanceTimeBy(2)

        assertNull(thumb.await())
    }

    @Test fun thumbnailsAreAskedOneAtATime() = runTest {
        val r = connected()
        r.player.holdThumbs = true

        val first = async { r.link.thumb("a") }
        val second = async { r.link.thumb("b") }
        runCurrent()
        assertEquals(listOf("a"), r.player.heldThumbs)

        r.player.answerThumb("a")
        runCurrent()
        assertTrue(first.isCompleted)
        assertEquals(listOf("a", "b"), r.player.heldThumbs)
        assertFalse(second.isCompleted)
    }

    @Test fun aLateThumbnailIsNotHandedToTheNextCaller() = runTest {
        val r = connected()
        val a = byteArrayOf(1)
        val b = byteArrayOf(2)
        r.player.thumbs = mapOf("a" to a, "b" to b)
        r.player.holdThumbs = true

        assertNull(r.link.thumb("a")) // timed out
        val next = async { r.link.thumb("b") }
        runCurrent()

        r.player.answerThumb("a") // the late answer to the first request
        runCurrent()
        assertFalse(next.isCompleted)

        r.player.answerThumb("b")
        assertContentEquals(b, next.await())
    }
}
