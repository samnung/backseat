package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.remote.net.Discovery
import kotlinx.coroutines.async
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

class RemoteViewModelTest {

    private class Harness(private val scope: TestScope, lastHost: String? = null, answering: Set<String> = setOf(ANDROID)) {
        val connector = FakeConnector().apply {
            this.answering = answering
            clock = { scope.currentTime }
        }
        val store = FakeHostStore(lastHost)
        val pairings = pairingStore(pairingWith(PLAYER_ID))
        val logged = mutableListOf<String>()
        val vm = RemoteViewModel(connector, Discovery(connector), store, pairings, "Test", scope.backgroundScope, log = { logged += it })
        val ui get() = vm.ui.value
        val link get() = connector.links.last()

        fun connect(state: PlayerState = PlayerState()) {
            vm.start()
            scope.runCurrent()
            link.push(state)
            scope.runCurrent()
        }
    }

    private fun TestScope.harness(lastHost: String? = null, answering: Set<String> = setOf(ANDROID)) =
        Harness(this, lastHost, answering)

    @Test fun firstStateMeansConnected() = runTest {
        val h = harness()
        h.vm.start()
        runCurrent()
        // The socket is open but the Android has not reported anything yet.
        assertEquals(1, h.connector.opened.size)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.vm.host)
        assertNull(h.store.lastHost)

        h.link.push(PlayerState(volume = 7))
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(7, h.ui.player?.volume)
        assertEquals(ANDROID, h.vm.host)
        assertEquals(ANDROID, h.store.lastHost)
    }

    @Test fun whatEndsAnAttemptIsLoggedWithoutItsMessage() = runTest {
        val h = harness()
        h.connector.pingError = IllegalStateException("what the player sent")
        h.connector.openError = IllegalArgumentException("what the player sent")
        h.vm.start()
        advanceTimeBy(1_100)
        assertEquals(listOf("wifi: an attempt ended on IllegalStateException", "wifi: no link: IllegalArgumentException"), h.logged)
    }

    @Test fun sendDoesNotChangeStateByItself() = runTest {
        val h = harness()
        h.connect(PlayerState(locked = false))
        h.vm.send(Command.SetLock(true))
        runCurrent()
        assertEquals(listOf<Command>(Command.SetLock(true)), h.link.sent)
        assertFalse(h.ui.player!!.locked)
        h.link.push(PlayerState(locked = true))
        runCurrent()
        assertTrue(h.ui.player!!.locked)
    }

    @Test fun commandsAreSentInOrder() = runTest {
        val h = harness()
        h.connect()
        h.vm.send(Command.Play)
        h.vm.send(Command.Next)
        h.vm.send(Command.VolumeStep(1))
        runCurrent()
        assertEquals(listOf(Command.Play, Command.Next, Command.VolumeStep(1)), h.link.sent)
    }

    @Test fun sendBeforeConnectedDoesNothing() = runTest {
        val h = harness()
        h.vm.send(Command.Play)
        h.vm.start()
        runCurrent()
        h.vm.send(Command.Pause) // socket open, but no State yet
        runCurrent()
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(emptyList(), h.link.sent)
    }

    @Test fun socketCloseGoesBackToSearchingAndReconnects() = runTest {
        val h = harness()
        h.connect(PlayerState(volume = 3))
        val before = h.connector.opened.size
        h.link.close()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.ui.player)
        assertNull(h.vm.host)

        advanceTimeBy(999)
        assertEquals(before, h.connector.opened.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(before + 1, h.connector.opened.size)
    }

    @Test fun ladderIs1s2s5s5s() = runTest {
        val h = harness()
        h.connector.openError = RuntimeException("refused")
        h.vm.start()
        runCurrent()
        val opens = h.connector.openTimes
        advanceTimeBy(20_000)
        runCurrent()
        val gaps = opens.zipWithNext { a, b -> b - a }.take(4)
        assertEquals(listOf(1_000L, 2_000L, 5_000L, 5_000L), gaps)
    }

    @Test fun aStateResetsTheLadder() = runTest {
        val h = harness()
        h.connector.openError = RuntimeException("refused")
        h.vm.start()
        advanceTimeBy(3_500) // opens at 0, 1 000 and 3 000: the next wait is 5 s
        h.connector.openError = null
        advanceTimeBy(4_500) // the open at 8 000 works
        runCurrent()
        assertEquals(listOf(0L, 1_000L, 3_000L, 8_000L), h.connector.openTimes)
        h.link.push(PlayerState())
        runCurrent()
        h.link.close()
        runCurrent()
        val opens = h.connector.opened.size
        advanceTimeBy(999)
        assertEquals(opens, h.connector.opened.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(opens + 1, h.connector.opened.size)
    }

    @Test fun openThrowingIsTreatedLikeAClosedSocket() = runTest {
        val h = harness()
        h.connector.openError = RuntimeException("refused")
        h.vm.start()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        h.connector.openError = null
        advanceTimeBy(1_000)
        runCurrent()
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
    }

    @Test fun linkClosingBeforeAnyStateIsRetried() = runTest {
        val h = harness()
        h.vm.start()
        runCurrent()
        h.link.close()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, h.connector.opened.size)
    }

    @Test fun threeFailedAttemptsMeanNotConnectedAndItKeepsRetryingEveryFiveSeconds() = runTest {
        val h = harness(answering = emptySet())
        h.vm.start()
        // find 1 ends at 1 500, find 2 starts at 2 500 and ends at 4 000, find 3 starts at 6 000, ends at 7 500
        advanceTimeBy(7_499)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
        assertEquals(0, h.connector.opened.size)

        // Next find starts 5 000 ms later, and stays NotConnected while searching.
        val pingsBefore = h.connector.pinged.size
        advanceTimeBy(4_999)
        assertEquals(pingsBefore, h.connector.pinged.size)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(h.connector.pinged.size > pingsBefore)
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
    }

    @Test fun recoversFromNotConnectedWhenTheAndroidAppears() = runTest {
        val h = harness(answering = emptySet())
        h.vm.start()
        advanceTimeBy(7_500)
        runCurrent()
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
        h.connector.answering = setOf(ANDROID)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, h.connector.opened.size)
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
    }

    @Test fun otherVersionIsMismatchAndSendsNothing() = runTest {
        val h = harness()
        h.connect(PlayerState(protocolVersion = PROTOCOL_VERSION + 1))
        assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
        assertNull(h.ui.player)
        assertNull(h.vm.host)
        h.vm.send(Command.Play)
        runCurrent()
        assertTrue(h.link.sent.isEmpty())
        assertNull(h.store.lastHost)
        assertEquals(0, h.connector.libraryCalls)
    }

    @Test fun laterMatchingStateRecoversFromMismatch() = runTest {
        val h = harness()
        h.connect(PlayerState(protocolVersion = PROTOCOL_VERSION + 1))
        h.link.push(PlayerState(protocolVersion = PROTOCOL_VERSION, volume = 4))
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(4, h.ui.player?.volume)
        h.vm.send(Command.Play)
        runCurrent()
        assertEquals(listOf<Command>(Command.Play), h.link.sent)
        // and the socket was never reopened
        assertEquals(1, h.connector.opened.size)
    }

    @Test fun mismatchingStateDoesNotUpdatePlayer() = runTest {
        val h = harness()
        h.connect(PlayerState(volume = 4))
        h.link.push(PlayerState(protocolVersion = 99, volume = 9))
        runCurrent()
        assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
        assertNull(h.ui.player)
    }

    @Test fun errorFramesAreIgnored() = runTest {
        val h = harness()
        h.connect(PlayerState(volume = 4))
        h.link.push(Reply.Error("bad_message"))
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(4, h.ui.player?.volume)
    }

    @Test fun libraryFetchedAfterConnecting() = runTest {
        val h = harness()
        h.connector.libraryResult = library(1)
        h.connect(PlayerState(libraryRevision = 1))
        assertEquals(1, h.connector.libraryCalls)
        assertEquals(library(1), h.ui.library)
    }

    @Test fun libraryRefetchedWhenRevisionChanges() = runTest {
        val h = harness()
        h.connector.libraryResult = library(1)
        h.connect(PlayerState(libraryRevision = 1))
        h.connector.libraryResult = library(2)
        h.link.push(PlayerState(libraryRevision = 2))
        runCurrent()
        assertEquals(2, h.connector.libraryCalls)
        assertEquals(library(2), h.ui.library)
    }

    @Test fun libraryNotRefetchedWhileRevisionStaysTheSame() = runTest {
        val h = harness()
        h.connector.libraryResult = library(1)
        h.connect(PlayerState(libraryRevision = 1))
        repeat(5) {
            h.link.push(PlayerState(libraryRevision = 1, positionMs = it * 1000L))
            runCurrent()
        }
        assertEquals(1, h.connector.libraryCalls)
    }

    @Test fun failedLibraryFetchKeepsThePreviousOneAndRetriesOnTheNextRevision() = runTest {
        val h = harness()
        h.connector.libraryResult = library(1)
        h.connect(PlayerState(libraryRevision = 1))
        h.connector.libraryResult = null
        h.link.push(PlayerState(libraryRevision = 2))
        runCurrent()
        assertEquals(library(1), h.ui.library)
        // Same revision again: no hammering.
        h.link.push(PlayerState(libraryRevision = 2))
        runCurrent()
        assertEquals(2, h.connector.libraryCalls)
        h.connector.libraryResult = library(3)
        h.link.push(PlayerState(libraryRevision = 3))
        runCurrent()
        assertEquals(library(3), h.ui.library)
    }

    @Test fun failedLibraryFetchIsRetriedWhileConnected() = runTest {
        val h = harness()
        h.connect(PlayerState(libraryRevision = 1)) // libraryResult is null: the fetch fails
        assertEquals(1, h.connector.libraryCalls)
        assertNull(h.ui.library)
        // Retried by itself, without a new revision: after 1 s, 2 s, then every 5 s.
        h.link.push(PlayerState(libraryRevision = 1)) // keeps the link alive; asks for nothing more
        advanceTimeBy(999)
        runCurrent()
        assertEquals(1, h.connector.libraryCalls)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, h.connector.libraryCalls)
        h.link.push(PlayerState(libraryRevision = 1))
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(3, h.connector.libraryCalls)
        h.link.push(PlayerState(libraryRevision = 1))
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(3, h.connector.libraryCalls)
        h.connector.libraryResult = library(1)
        h.link.push(PlayerState(libraryRevision = 1))
        advanceTimeBy(1)
        runCurrent()
        assertEquals(4, h.connector.libraryCalls)
        assertEquals(library(1), h.ui.library)
        // Fetched: nothing more while the revision stays the same.
        repeat(5) {
            h.link.push(PlayerState(libraryRevision = 1))
            advanceTimeBy(5_000)
            runCurrent()
        }
        assertEquals(4, h.connector.libraryCalls)
    }

    @Test fun libraryRetriesStopWithStop() = runTest {
        val h = harness()
        h.connect(PlayerState(libraryRevision = 1)) // the fetch fails
        assertEquals(1, h.connector.libraryCalls)
        h.vm.stop()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, h.connector.libraryCalls)
    }

    @Test fun failedLibraryFetchIsRetriedOnReconnect() = runTest {
        val h = harness()
        h.connect(PlayerState(libraryRevision = 1)) // libraryResult is null: the fetch fails
        assertNull(h.ui.library)
        h.connector.libraryResult = library(1)
        h.link.close()
        advanceTimeBy(1_000)
        runCurrent()
        h.link.push(PlayerState(libraryRevision = 1))
        runCurrent()
        assertEquals(library(1), h.ui.library)
    }

    @Test fun leavingConnectedClearsPlayerButKeepsLibrary() = runTest {
        val h = harness()
        h.connector.libraryResult = library(1)
        h.connect(PlayerState(libraryRevision = 1))
        h.link.close()
        runCurrent()
        assertNull(h.ui.player)
        assertEquals(library(1), h.ui.library)
    }

    @Test fun aStateArrivingDuringTheLibraryFetchWins() = runTest {
        val h = harness()
        h.connector.libraryDelayMs = 500
        h.connector.libraryResult = library(1)
        h.connect(PlayerState(libraryRevision = 1))
        advanceTimeBy(100)
        h.connector.libraryResult = library(2)
        h.link.push(PlayerState(libraryRevision = 2))
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(2, h.connector.libraryCalls)
        assertEquals(library(2), h.ui.library)
    }

    @Test fun stateDuringLibraryFetchIsShownAtOnce() = runTest {
        val h = harness()
        h.connector.libraryDelayMs = 500
        h.connector.libraryResult = library(1)
        h.connect(PlayerState(libraryRevision = 1))
        h.link.push(PlayerState(libraryRevision = 1, volume = 9))
        runCurrent()
        assertEquals(9, h.ui.player?.volume)
        assertNull(h.ui.library)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(library(1), h.ui.library)
    }

    @Test fun stopThenStartBeginsFromSearching() = runTest {
        val h = harness()
        h.connect()
        h.vm.stop()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.ui.player)
        assertNull(h.vm.host)
        h.vm.start()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertEquals(2, h.connector.opened.size)
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
    }

    @Test fun stopWhileConnectedClosesTheSocketAndNothingRunsAfterwards() = runTest {
        val h = harness()
        h.connect()
        h.vm.stop()
        runCurrent()
        assertTrue(h.link.closed)
        val snapshot = h.ui
        val pings = h.connector.pinged.size
        advanceTimeBy(60_000)
        assertEquals(snapshot, h.ui)
        assertEquals(pings, h.connector.pinged.size)
        assertEquals(1, h.connector.opened.size)
        h.vm.send(Command.Play)
        runCurrent()
        assertTrue(h.link.sent.isEmpty())
    }

    @Test fun stopDuringAFindStopsIt() = runTest {
        val h = harness(answering = emptySet())
        h.vm.start()
        advanceTimeBy(500) // pings in flight
        h.vm.stop()
        val pings = h.connector.pinged.size
        advanceTimeBy(60_000)
        assertEquals(pings, h.connector.pinged.size)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertEquals(0, h.connector.opened.size)
    }

    @Test fun stopDuringARetryWaitStopsIt() = runTest {
        val h = harness()
        h.connect()
        h.link.close()
        runCurrent()
        advanceTimeBy(500) // inside the 1 s wait
        h.vm.stop()
        advanceTimeBy(60_000)
        assertEquals(1, h.connector.opened.size)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
    }

    @Test fun stopWhileNotConnectedStopsRetrying() = runTest {
        val h = harness(answering = emptySet())
        h.vm.start()
        advanceTimeBy(8_000)
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
        h.vm.stop()
        val pings = h.connector.pinged.size
        advanceTimeBy(60_000)
        assertEquals(pings, h.connector.pinged.size)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
    }

    @Test fun startWhileStartedAndStopWhileStoppedDoNothing() = runTest {
        val h = harness()
        h.vm.stop()
        h.vm.start()
        h.vm.start()
        runCurrent()
        assertEquals(1, h.connector.opened.size)
        h.link.push(PlayerState())
        runCurrent()
        h.vm.start()
        runCurrent()
        assertEquals(1, h.connector.opened.size)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        h.vm.stop()
        h.vm.stop()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
    }

    @Test fun quickStartStopStartHasOneSocketAndOneLoop() = runTest {
        val h = harness()
        h.connector.pingLatencyMs = 50
        h.vm.start()
        advanceTimeBy(10)
        h.vm.stop()
        h.vm.start()
        advanceTimeBy(200)
        runCurrent()
        assertEquals(1, h.connector.links.size)
        h.link.push(PlayerState())
        runCurrent()
        h.link.close()
        advanceTimeBy(1_200)
        runCurrent()
        assertEquals(2, h.connector.links.size)
        // The second socket stays open without a State (for less than the silence limit): a second
        // loop would have opened more.
        advanceTimeBy(5_000)
        assertEquals(2, h.connector.links.size)
        assertTrue(h.connector.links[1].collecting)
        assertTrue(h.connector.links[0].closed)
    }

    @Test fun rememberedHostThatAnswersIsOpenedImmediately() = runTest {
        val h = harness(lastHost = ANDROID)
        h.vm.start()
        runCurrent()
        assertEquals(listOf(0L), h.connector.openTimes)
        assertEquals(listOf(ANDROID), h.connector.pinged)
    }

    @Test fun staleRememberedHostFallsBackToTheSweepAfter150ms() = runTest {
        val h = harness(lastHost = "172.20.10.9")
        h.vm.start()
        advanceTimeBy(149)
        assertEquals(0, h.connector.opened.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(150L), h.connector.openTimes)
        assertEquals(listOf(ANDROID), h.connector.opened)
    }

    @Test fun theLinkIsOpenedWithTheStoredPairing() = runTest {
        val h = harness()
        h.connect()
        assertSame(h.pairings.pairing, h.connector.opens.single().pairing)
        assertTrue(h.connector.pairCalls.isEmpty())
        assertNull(h.ui.pairing)
    }

    @Test fun thumbComesFromTheLinkInUseAndIsNullWithoutOne() = runTest {
        val h = harness()
        h.connector.thumbResult = byteArrayOf(1, 2)
        assertNull(h.vm.thumb("v1"))
        h.connect()
        assertNotNull(h.vm.thumb("v1"))
        assertEquals(listOf(ANDROID to "v1"), h.connector.thumbCalls)
        h.link.close()
        runCurrent()
        assertNull(h.vm.thumb("v1"))
        assertEquals(1, h.connector.thumbCalls.size)
    }

    @Test fun thumbnailsAreAskedForOneAtATimeAndCancelledCallersLeaveTheQueue() = runTest {
        val h = harness()
        h.connector.thumbResult = byteArrayOf(1)
        h.connector.thumbDelayMs = 1_000
        h.connect()
        val asked = (1..20).map { n -> backgroundScope.async { h.vm.thumb("v$n") } }
        runCurrent()
        assertEquals(listOf("v1"), h.connector.thumbCalls.map { it.second }) // one at a time
        // The list is scrolled on: everyone after the second gives up.
        asked.drop(2).forEach { it.cancel() }
        h.link.push(PlayerState()) // keeps the link alive
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf("v1", "v2"), h.connector.thumbCalls.map { it.second })
        assertNotNull(asked[0].await())
        assertNotNull(asked[1].await())
    }

    @Test fun aCallerThatGivesUpHoldsTheNextOneBackOnlyUntilItsAnswer() = runTest {
        val h = harness()
        h.connector.thumbResult = byteArrayOf(1)
        h.connector.thumbDelayMs = 1_000
        h.connect()
        val first = backgroundScope.async { h.vm.thumb("v1") }
        val second = backgroundScope.async { h.vm.thumb("v2") }
        advanceTimeBy(500)
        first.cancel() // its request is out: it runs to its answer, and the link stays
        advanceTimeBy(499)
        runCurrent()
        assertEquals(listOf("v1"), h.connector.thumbCalls.map { it.second })
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("v1", "v2"), h.connector.thumbCalls.map { it.second })
        h.link.push(PlayerState())
        advanceTimeBy(1_000)
        assertNotNull(second.await())
        assertEquals(1, h.connector.links.size)
        assertFalse(h.link.closed)
    }

    @Test fun aCommandIsNotHeldUpByAThumbnail() = runTest {
        val h = harness()
        h.connector.thumbResult = byteArrayOf(1)
        h.connector.thumbDelayMs = 4_000
        h.connect()
        backgroundScope.async { h.vm.thumb("v1") }
        backgroundScope.async { h.vm.thumb("v2") }
        advanceTimeBy(100)
        h.vm.send(Command.Play)
        runCurrent()
        assertEquals(listOf<Command>(Command.Play), h.link.sent)
    }

    // Silence: a dead Android sends no FIN, so a link that says nothing is as good as closed.

    @Test fun silentLinkIsTreatedAsClosedAfterSixSeconds() = runTest {
        val h = harness()
        h.connect(PlayerState(volume = 3)) // the State arrives at t = 0
        advanceTimeBy(5_999)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(6_000, currentTime)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.ui.player)
        assertNull(h.vm.host)
        assertTrue(h.link.closed) // the collector was cancelled, which closes the socket
        // The ladder runs: the reconnect attempt comes 1 s later.
        advanceTimeBy(999)
        assertEquals(1, h.connector.opened.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, h.connector.opened.size)
        assertEquals(7_000, h.connector.openTimes.last())
    }

    @Test fun linkThatNeverSendsAnythingIsDroppedToo() = runTest {
        val h = harness()
        h.vm.start()
        runCurrent()
        assertEquals(0L, h.connector.openTimes.single())
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(h.link.closed)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, h.connector.opened.size)
    }

    @Test fun aLinkSendingEveryTwoSecondsStaysConnected() = runTest {
        val h = harness()
        h.connect(PlayerState(volume = 3))
        repeat(60) {
            advanceTimeBy(2_000)
            h.link.push(PlayerState(volume = 3))
            runCurrent()
        }
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.connector.opened.size)
        assertFalse(h.link.closed)
    }

    @Test fun mismatchingStatesAndErrorFramesCountAsNotSilent() = runTest {
        val h = harness()
        h.connect(PlayerState(protocolVersion = PROTOCOL_VERSION + 1))
        repeat(10) {
            advanceTimeBy(4_000)
            h.link.push(if (it % 2 == 0) Reply.Error("bad_message") else Reply.State(PlayerState(protocolVersion = PROTOCOL_VERSION + 1)))
            runCurrent()
        }
        assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
        assertEquals(1, h.connector.opened.size)
    }

    // Failed attempts of any kind count toward NotConnected.

    @Test fun threeOpenFailuresInARowMeanNotConnected() = runTest {
        val h = harness()
        h.connector.openError = RuntimeException("refused")
        h.vm.start()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(1_000)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(2_000) // third attempt at 3 000
        runCurrent()
        assertEquals(3, h.connector.opened.size)
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(4, h.connector.opened.size)
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
    }

    @Test fun silentLinksWithoutAStateAlsoCountAsFailedAttempts() = runTest {
        val h = harness()
        h.vm.start()
        advanceTimeBy(6_000 * 3 + 1_000 + 2_000) // three silent links and their waits
        runCurrent()
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
    }

    @Test fun aFirstStateResetsTheFailedAttemptCount() = runTest {
        val h = harness()
        h.connector.openError = RuntimeException("refused")
        h.vm.start()
        advanceTimeBy(1_500) // two failed attempts (0 and 1 000)
        h.connector.openError = null
        advanceTimeBy(2_000) // the third attempt, at 3 000, works
        runCurrent()
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        // Now two failures after a State must not reach NotConnected (they would if the count had stayed at 2).
        h.connector.openError = RuntimeException("refused")
        h.link.close()
        runCurrent()
        advanceTimeBy(1_000) // attempt fails
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(2_000) // attempt fails
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(5_000) // the third failure in a row since the State
        runCurrent()
        assertEquals(ConnectionStatus.NotConnected, h.ui.status)
    }

    // open() has its own bound.

    @Test fun openThatNeverReturnsIsGivenUpAfterThreeSeconds() = runTest {
        val h = harness()
        h.connector.openHangs = true
        h.vm.start()
        advanceTimeBy(2_999)
        assertEquals(1, h.connector.opened.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(1_000) // the ladder's 1 s
        runCurrent()
        assertEquals(2, h.connector.opened.size)
        assertEquals(4_000, h.connector.openTimes.last())
    }

    @Test fun stopDuringOpenStopsEverything() = runTest {
        val h = harness()
        h.connector.openHangs = true
        h.vm.start()
        advanceTimeBy(1_000)
        h.vm.stop()
        advanceTimeBy(60_000)
        assertEquals(1, h.connector.opened.size)
        assertEquals(ConnectionStatus.Searching, h.ui.status)
    }

    @Test fun anUnexpectedExceptionDoesNotEndRetrying() = runTest {
        val h = harness()
        h.connector.pingError = IllegalStateException("bug")
        h.vm.start()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        advanceTimeBy(1_000)
        runCurrent()
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
    }

    @Test fun ladderAfterADropFromConnectedIs1s2s5s5s() = runTest {
        val h = harness()
        h.connect()
        h.connector.openError = RuntimeException("refused") // from now on every attempt fails
        h.link.close()
        runCurrent()
        val closedAt = currentTime
        advanceTimeBy(20_000)
        runCurrent()
        val attempts = listOf(closedAt) + h.connector.openTimes.drop(1)
        assertEquals(listOf(1_000L, 2_000L, 5_000L, 5_000L), attempts.zipWithNext { a, b -> b - a }.take(4))
    }
}
