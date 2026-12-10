package app.backseat.remote.ble

import app.backseat.protocol.BleReply
import app.backseat.protocol.BleRequest
import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.LibrarySection
import app.backseat.protocol.PlayerState
import app.backseat.protocol.ServerMessage
import app.backseat.protocol.VideoItem
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BluetoothLinkTest {
    private class Rig(scope: TestScope, maxFragment: Int = 20) {
        val player = FakePlayer("p").apply { this.maxFragment = maxFragment }
        val connection = FakeBleConnection(player)
        var forgotten = 0
        val link = BluetoothLink(connection, onForgotten = { forgotten++ })
        val received = mutableListOf<ServerMessage>()
        var ended = false

        init {
            scope.backgroundScope.launch { connection.subscribe() }
            scope.runCurrent()
            scope.advanceTimeBy(20)
        }

        fun collect(scope: TestScope) = scope.backgroundScope.launch {
            link.messages.collect { received += it }
            ended = true
        }
    }

    private fun bigLibrary(videos: Int) = LibraryResponse(
        revision = 4,
        continueVideoId = null,
        sections = listOf(LibrarySection("Animals", List(videos) { VideoItem("v$it", "Farm animals $it", "Animals", 300_000, 0, true) })),
    )

    @Test fun statesComeInPiecesAndOutWhole() = runTest {
        val r = Rig(this)
        r.collect(this)
        r.connection.state(PlayerState(volume = 3, title = "A title long enough to need several fragments"))
        r.connection.state(PlayerState(volume = 4))
        runCurrent()
        assertEquals(
            listOf<ServerMessage>(
                ServerMessage.State(PlayerState(volume = 3, title = "A title long enough to need several fragments")),
                ServerMessage.State(PlayerState(volume = 4)),
            ),
            r.received,
        )
    }

    @Test fun commandsAreWrittenWholeInFragmentsThatFit() = runTest {
        for (size in listOf(20, 23, 182, 512)) {
            val r = Rig(this, maxFragment = size)
            r.collect(this)
            val commands = listOf(Command.PlayVideo("a-video-id-that-is-quite-long"), Command.VolumeStep(1), Command.SeekBy(-10_000))
            for (c in commands) launch { r.link.send(c) }
            advanceTimeBy(1_000)
            assertEquals<List<BleRequest>>(commands.map { BleRequest.Cmd(it) }, r.connection.requests, "fragments of $size")
            assertTrue(r.connection.written.all { it.size <= size })
        }
    }

    @Test fun anOverlargeReportedFragmentSizeIsCappedAt512() = runTest {
        val r = Rig(this, maxFragment = 4_000)
        launch { r.link.send(Command.PlayVideo("x".repeat(2_000))) }
        advanceTimeBy(1_000)
        assertTrue(r.connection.written.all { it.size <= 512 })
        assertEquals(1, r.connection.requests.size)
    }

    @Test fun theLibraryIsAskedForAndItsReplyReturned() = runTest {
        val r = Rig(this)
        r.collect(this)
        val library = async { r.link.library() }
        advanceTimeBy(100)
        assertEquals(listOf<BleRequest>(BleRequest.GetLibrary), r.connection.requests)
        r.connection.state(PlayerState(volume = 2)) // a state just before the reply still goes to the view model
        r.connection.reply(BleReply.Library(bigLibrary(300)), fragmentSize = 182)
        runCurrent()
        assertEquals(bigLibrary(300), library.await())
        assertEquals(listOf<ServerMessage>(ServerMessage.State(PlayerState(volume = 2))), r.received)
    }

    @Test fun aLibraryTooLargeForBluetoothIsNull() = runTest {
        val r = Rig(this)
        r.collect(this)
        val library = async { r.link.library() }
        advanceTimeBy(100)
        r.connection.reply(BleReply.Error(BleReply.Error.TOO_LARGE))
        runCurrent()
        assertNull(library.await())
        assertFalse(r.ended)
    }

    @Test fun aLibraryThatNeverComesIsNullAfterNinetySeconds() = runTest {
        val r = Rig(this)
        r.collect(this)
        val library = async { r.link.library() }
        advanceTimeBy(89_000)
        assertFalse(library.isCompleted)
        advanceTimeBy(2_000)
        assertNull(library.await())
    }

    @Test fun everyFragmentCountsAsActivity() = runTest {
        val r = Rig(this)
        r.collect(this)
        var ticks = 0
        backgroundScope.launch { r.link.activity.collect { ticks++ } }
        runCurrent()
        repeat(3) {
            r.connection.fragments(byteArrayOf(it.toByte()))
            runCurrent()
        }
        assertEquals(3, ticks)
        assertTrue(r.received.isEmpty()) // no message yet: three fragments of one that never ended
    }

    @Test fun notPairedForgetsThisPlayerAndEndsTheLink() = runTest {
        val r = Rig(this)
        r.collect(this)
        r.connection.reply(BleReply.Error(BleReply.Error.NOT_PAIRED))
        runCurrent()
        assertEquals(1, r.forgotten)
        assertTrue(r.ended)
        assertTrue(r.connection.disconnected)
    }

    @Test fun otherErrorsAndUnknownMessagesAreIgnored() = runTest {
        val r = Rig(this)
        r.collect(this)
        r.connection.reply(BleReply.Error(BleReply.Error.BAD_MESSAGE))
        r.connection.fragments(byteArrayOf(0x80.toByte()) + """{"type":"Future","x":1}""".encodeToByteArray())
        r.connection.state(PlayerState(volume = 5))
        runCurrent()
        assertEquals(listOf(ServerMessage.Error("bad_message"), ServerMessage.State(PlayerState(volume = 5))), r.received)
        assertFalse(r.ended)
        assertEquals(0, r.forgotten)
    }

    @Test fun aWriteThatFailsEndsTheLinkAndNothingMoreIsWritten() = runTest {
        val r = Rig(this)
        r.collect(this)
        r.player.writeOutcomes += listOf(null, BleFailure.Failed) // the second fragment of the first command
        launch { r.link.send(Command.PlayVideo("long-enough-for-three-fragments")) }
        advanceTimeBy(100)
        assertTrue(r.connection.disconnected)
        assertTrue(r.ended)
        assertEquals(1, r.connection.written.size)
        launch { r.link.send(Command.Play) }
        advanceTimeBy(100)
        assertEquals(1, r.connection.written.size)
        assertEquals(0, r.forgotten)
    }

    @Test fun aWriteRefusedForAuthorizationForgetsThisPlayer() = runTest {
        for (failure in listOf(BleFailure.NotAuthorized, BleFailure.NotPaired)) {
            val r = Rig(this)
            r.collect(this)
            r.player.writeOutcomes += failure
            launch { r.link.send(Command.Play) }
            advanceTimeBy(100)
            assertEquals(1, r.forgotten, "$failure")
            assertTrue(r.ended)
        }
    }

    @Test fun aWriteThatHangsEndsTheLinkAfterFiveSeconds() = runTest {
        val r = Rig(this)
        r.collect(this)
        r.player.writeHangs = true
        launch { r.link.send(Command.Play) }
        advanceTimeBy(4_900)
        assertFalse(r.ended)
        advanceTimeBy(200)
        assertTrue(r.ended)
    }

    @Test fun theConnectionDroppingEndsTheMessagesAndAnyLibraryWait() = runTest {
        val r = Rig(this)
        r.collect(this)
        val library = async { r.link.library() }
        advanceTimeBy(100)
        r.connection.drop()
        runCurrent()
        assertTrue(r.ended)
        assertNull(library.await())
    }

    @Test fun cancellingTheCollectorDisconnects() = runTest {
        val r = Rig(this)
        val job = r.collect(this)
        runCurrent()
        job.cancel()
        runCurrent()
        assertTrue(r.connection.disconnected)
    }
}
