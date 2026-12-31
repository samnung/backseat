package app.backseat.remote

import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.NotPairedException
import app.backseat.remote.net.PairOutcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val HOST = "172.20.10.5"
private const val CODE = "123456"

/** Pairing over Wi-Fi: the offer, the code, and what a refusal does. */
class RemoteViewModelPairingTest {

    private class Harness(private val scope: TestScope, stored: Pairing?) {
        val connector = FakeConnector().apply {
            answering = setOf(HOST)
            clock = { scope.currentTime }
        }
        val pairings = pairingStore(stored)
        val vm = RemoteViewModel(connector, Discovery(connector), FakeHostStore(), pairings, "Test phone", scope.backgroundScope)
        val ui get() = vm.ui.value
        val link get() = connector.links.last()

        /** Every value [ui] takes from now on, none skipped. */
        fun record(): List<RemoteUiState> {
            val seen = mutableListOf<RemoteUiState>()
            scope.backgroundScope.launch(Dispatchers.Unconfined) { vm.ui.collect { seen += it } }
            return seen
        }

        fun start() {
            vm.start()
            scope.runCurrent()
        }

        fun submit(code: String = CODE) {
            vm.submitCode(code)
            scope.runCurrent()
        }

        /** No Hello ever went to a player whose id is not the pairing's. */
        fun assertNoHelloToAnotherPlayer() {
            assertTrue(connector.opens.all { it.pairing.playerId == it.hostPlayer }, "an open to another player")
        }
    }

    private fun TestScope.harness(stored: Pairing? = null) = Harness(this, stored)

    @Test fun noPairingAndPairingClosedShowsPairThisPhone() = runTest {
        val h = harness()
        h.start()
        // A Wi-Fi offer shows at once: no waiting for a failed attempt as Bluetooth's hint does.
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertNull(h.ui.codeNote)
        advanceTimeBy(30_000)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertTrue(h.connector.opens.isEmpty())
        assertTrue(h.connector.pinged.count { it == HOST } >= 30) // asked every second for its pairing mode
    }

    @Test fun pairingOpenShowsEnterCode() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.start()
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        // The player's pairing mode closes, and opens again: the hint follows within a second.
        h.connector.pairingOpen = false
        advanceTimeBy(1_001)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        h.connector.pairingOpen = true
        advanceTimeBy(1_000)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertTrue(h.connector.opens.isEmpty())
    }

    @Test fun theRightCodeConnects() = runTest {
        val h = harness()
        val made = pairingWith(PLAYER_ID, key = 7)
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(made)
        h.connector.pairLatencyMs = 500
        h.start()
        h.submit()
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        advanceTimeBy(499)
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        assertNull(h.pairings.pairing)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(HOST to CODE), h.connector.pairCalls)
        assertEquals(listOf("Test phone"), h.connector.pairNames)
        assertSame(made, h.pairings.pairing)
        // Connected at once with it, over the same host; "Pairing…" until the first state.
        assertSame(made, h.connector.opens.single().pairing)
        assertEquals(HOST, h.connector.opens.single().host)
        assertEquals(500L, h.connector.openTimes.single())
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        h.link.push(PlayerState(volume = 4))
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(4, h.ui.player?.volume)
        assertNull(h.ui.pairing)
        assertNull(h.ui.codeNote)
        // And the link dropping later shows no stale "Pairing…".
        h.link.close()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.ui.pairing)
    }

    @Test fun aPairingThePlayerRefusesAtOnceShowsTheEntryAgain() = runTest {
        // The player never kept this remote (its closing message was lost, say): the new pairing is refused.
        val h = harness()
        val made = pairingWith(PLAYER_ID, key = 7)
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(made)
        h.connector.openError = NotPairedException()
        h.start()
        h.submit()
        assertSame(made, h.connector.opens.single().pairing)
        assertSame(made, h.pairings.pairing) // kept, as any refused pairing is
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        // Nor across the 10 s retry, refused again.
        val seen = h.record()
        advanceTimeBy(10_001)
        assertEquals(2, h.connector.opens.size)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertTrue(seen.none { it.pairing == PairingHint.Pairing }, "back on Pairing: $seen")
        // And a code can be tried again.
        h.connector.pairOutcome = PairOutcome.WrongCode
        h.submit()
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
    }

    @Test fun aConnectThatFailsAfterPairingDoesNotStayOnPairing() = runTest {
        for (failure in listOf("the socket cannot be opened", "the open takes too long", "the link ends before a state")) {
            val h = harness()
            h.connector.pairingOpen = true
            h.connector.pairOutcome = PairOutcome.Paired(pairingWith(PLAYER_ID, key = 7))
            when (failure) {
                "the socket cannot be opened" -> h.connector.openError = RuntimeException("refused")
                "the open takes too long" -> h.connector.openHangs = true
            }
            h.start()
            h.submit()
            assertEquals(1, h.connector.opens.size, failure)
            when (failure) {
                "the open takes too long" -> {
                    advanceTimeBy(2_999)
                    assertEquals(PairingHint.Pairing, h.ui.pairing, failure) // the link is still being opened
                    advanceTimeBy(1)
                    runCurrent()
                }
                "the link ends before a state" -> {
                    assertEquals(PairingHint.Pairing, h.ui.pairing, failure)
                    h.link.close()
                    runCurrent()
                }
            }
            assertTrue(h.ui.pairing != PairingHint.Pairing, "$failure: ${h.ui}")
            // Nothing is being tried from now on, retries included: never "Pairing…" again.
            h.connector.openHangs = false
            val seen = h.record()
            advanceTimeBy(30_000)
            assertTrue(h.connector.opens.size > 1, failure)
            assertTrue(seen.none { it.pairing == PairingHint.Pairing }, "$failure: $seen")
            h.vm.stop()
        }
    }

    @Test fun aPairingWhosePlayerHasGoneLeavesNoPairingHint() = runTest {
        // The code pairs as the player leaves; only another player is found afterwards, and offered.
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(pairingWith(PLAYER_ID, key = 7))
        h.connector.pairLatencyMs = 5_000
        h.start()
        h.submit()
        h.connector.answering = emptySet() // the offer goes at 4 s, while the code is still being tried
        advanceTimeBy(4_500)
        h.connector.answering = setOf(HOST)
        h.connector.playerOf = mapOf(HOST to OTHER_PLAYER_ID)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(PairingHint.EnterCode, h.ui.pairing) // the other player, offered
        val seen = h.record()
        advanceTimeBy(30_000)
        assertTrue(seen.none { it.pairing == PairingHint.Pairing }, "stuck on Pairing: $seen")
        h.assertNoHelloToAnotherPlayer()
        assertTrue(h.connector.opens.isEmpty())
    }

    @Test fun aPairingMadeWhileTheOldOneIsTriedIsTriedAtOnceWhenTheOldIsRefused() = runTest {
        pairingMadeDuringAnOpen(oldOpenEnds = NotPairedException())
    }

    @Test fun aPairingMadeWhileTheOldOneIsTriedIsTriedAtOnceWhenTheOldFails() = runTest {
        pairingMadeDuringAnOpen(oldOpenEnds = RuntimeException("the socket broke"))
    }

    /**
     * The player refused the stored pairing; at its 10 s retry, while that open is in flight, a code
     * pairs. The old open then ends with [oldOpenEnds]: that says nothing about the new pairing, which is
     * opened at once, and "Pairing…" stays until it is up.
     */
    private fun TestScope.pairingMadeDuringAnOpen(oldOpenEnds: Exception) {
        val old = pairingWith(PLAYER_ID, key = 1)
        val made = pairingWith(PLAYER_ID, remote = "fedcba9876543210", key = 2)
        val h = harness(old)
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(made)
        h.connector.openErrorOf = { if (it === old) NotPairedException() else null }
        h.start()
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        h.connector.openLatencyMs = 2_000
        h.connector.openErrorOf = { if (it === old) oldOpenEnds else null }
        advanceTimeBy(10_001) // the old pairing's open starts at 10 s and runs until 12 s
        assertEquals(listOf(0L, 10_000L), h.connector.openTimes)
        advanceTimeBy(500)
        h.submit()
        assertSame(made, h.pairings.pairing)
        val seen = h.record()
        advanceTimeBy(1_499) // 11 999 ms
        assertEquals(2, h.connector.opens.size)
        advanceTimeBy(1)
        runCurrent() // the old open ends at 12 s
        assertSame(made, h.connector.opens.last().pairing)
        assertEquals(12_000L, h.connector.openTimes.last()) // at once, no retry tick or ladder wait
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        advanceTimeBy(2_000)
        runCurrent()
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        val beforeConnected = seen.takeWhile { it.status != ConnectionStatus.Connected }
        assertTrue(beforeConnected.all { it.pairing == PairingHint.Pairing }, "the hint left Pairing: $beforeConnected")
        h.vm.stop()
    }

    @Test fun aWrongCodeShowsNoMatchAndTheEntryAgain() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.WrongCode
        h.start()
        h.submit()
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
        assertNull(h.pairings.pairing)
        assertTrue(h.connector.opens.isEmpty())
        // The next code clears the note while it is tried.
        h.connector.pairLatencyMs = 300
        h.submit("654321")
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        assertNull(h.ui.codeNote)
        advanceTimeBy(300)
        runCurrent()
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
        assertEquals(listOf(CODE, "654321"), h.connector.pairCalls.map { it.second })
    }

    @Test fun aBrokenExchangeShowsNotFinished() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Failed
        h.start()
        h.submit()
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertEquals(CodeNote.NotFinished, h.ui.codeNote)
        assertNull(h.pairings.pairing)
    }

    @Test fun aClosedPairingModeLeavesNoNote() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.WrongCode
        h.start()
        h.submit()
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
        h.connector.pairOutcome = PairOutcome.Closed
        h.submit()
        assertNull(h.ui.codeNote)
        // Meanwhile the player's pairing mode has closed; the next ping says so.
        h.connector.pairingOpen = false
        advanceTimeBy(1_001)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
    }

    @Test fun aRefusedRemoteKeepsItsPairingAndAsksToPair() = runTest {
        val stored = pairingWith(PLAYER_ID)
        val h = harness(stored)
        h.connector.openError = NotPairedException()
        h.start()
        assertEquals(1, h.connector.opens.size)
        assertSame(stored, h.pairings.pairing) // kept: the refusal is not authenticated
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        // Tried again every 10 s, and not in between; the hint stays all along.
        val seen = h.record()
        advanceTimeBy(9_999)
        assertEquals(1, h.connector.opens.size)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(0L, 10_000L), h.connector.openTimes)
        assertSame(stored, h.pairings.pairing)
        assertTrue(seen.all { it.pairing == PairingHint.PairThisPhone }, "the hint went while it was tried: $seen")
        // The player knows it again (a backup came back, say): it connects with the same pairing.
        h.connector.openError = null
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(3, h.connector.opens.size)
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertTrue(h.connector.opens.all { it.pairing === stored })
        assertTrue(h.connector.pairCalls.isEmpty())
    }

    @Test fun theCodeEntryStaysWhileARefusedPairingIsTriedAgain() = runTest {
        val h = harness(pairingWith(PLAYER_ID))
        h.connector.openError = NotPairedException()
        h.start()
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        h.connector.pairingOpen = true // a parent opens "Add a remote" on the player
        advanceTimeBy(5_001)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        val seen = h.record()
        advanceTimeBy(10_000) // the stored pairing is tried again at 10 s, and refused again
        assertEquals(2, h.connector.opens.size)
        assertTrue(seen.all { it.pairing == PairingHint.EnterCode }, "the entry went while it was tried: $seen")
    }

    @Test fun aRefusedPairingStaysRefusedWhenTheSearchStartsOver() = runTest {
        val stored = pairingWith(PLAYER_ID)
        val h = harness(stored)
        h.connector.openError = NotPairedException()
        h.start()
        // The player drops off the network for a moment and comes back.
        h.connector.answering = emptySet()
        advanceTimeBy(4_001)
        assertNull(h.ui.pairing)
        h.connector.answering = setOf(HOST)
        advanceTimeBy(1_000)
        runCurrent()
        // Found again: still unpaired with it for this run, so no open before its 10 s.
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertEquals(1, h.connector.opens.size)
    }

    @Test fun aNewPairingReplacesTheOld() = runTest {
        val old = pairingWith(PLAYER_ID, key = 1)
        val made = pairingWith(PLAYER_ID, remote = "fedcba9876543210", key = 2)
        val h = harness(old)
        h.connector.openError = NotPairedException()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(made)
        h.start()
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        h.connector.openError = null
        h.submit()
        assertSame(made, h.pairings.pairing)
        assertEquals(listOf(old, made), h.connector.opens.map { it.pairing })
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        // The old one is not tried again, the link dropping included: it is gone.
        h.link.close()
        advanceTimeBy(20_000)
        assertTrue(h.connector.opens.size > 2)
        assertEquals(1, h.connector.opens.count { it.pairing === old })
    }

    @Test fun anotherPlayersPairingIsNeverOffered() = runTest {
        val stored = pairingWith(OTHER_PLAYER_ID)
        val h = harness(stored)
        h.connector.pairingOpen = true
        h.start()
        advanceTimeBy(60_000)
        // The only player in reach is not this remote's: offered for pairing, never sent a Hello.
        assertTrue(h.connector.opens.isEmpty())
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertSame(stored, h.pairings.pairing)
        // Pairing with it replaces the pairing, and only then is it opened.
        val made = pairingWith(PLAYER_ID, key = 5)
        h.connector.pairOutcome = PairOutcome.Paired(made)
        h.submit()
        assertSame(made, h.pairings.pairing)
        assertSame(made, h.connector.opens.single().pairing)
        h.assertNoHelloToAnotherPlayer()
    }

    @Test fun myPlayerTurningUpLaterWinsOverTheOneOffered() = runTest {
        val mine = "172.20.10.9"
        val h = harness(pairingWith(PLAYER_ID))
        h.connector.playerOf = mapOf(HOST to OTHER_PLAYER_ID)
        h.start()
        advanceTimeBy(1_500) // the search ends without mine: the other one is offered
        runCurrent()
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        h.connector.answering = setOf(HOST, mine)
        advanceTimeBy(10_000) // looked for again within 10 s
        runCurrent()
        assertEquals(mine, h.connector.opens.single().host)
        h.link.push(PlayerState())
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        h.assertNoHelloToAnotherPlayer()
    }

    @Test fun stoppingWhilePairingDoesNotLeaveItStuck() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairHangs = true
        h.start()
        h.submit()
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        // The app goes to the background while the code is tried.
        h.vm.stop()
        runCurrent()
        assertEquals(1, h.connector.pairsCancelled)
        assertNull(h.ui.pairing)
        // And comes back.
        val seen = h.record()
        h.start()
        advanceTimeBy(30_000)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertTrue(seen.none { it.pairing == PairingHint.Pairing }, "stuck on Pairing: $seen")
        // A code can be tried again.
        h.connector.pairHangs = false
        h.connector.pairOutcome = PairOutcome.WrongCode
        h.submit()
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
        assertEquals(2, h.connector.pairCalls.size)
    }

    @Test fun aCodeThatIsNotSixDigitsIsIgnored() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.start()
        for (code in listOf("", "12345", "1234567", "12a456", " 12345", "１２３４５６", "١٢٣٤٥٦")) {
            h.submit(code)
            assertEquals(PairingHint.EnterCode, h.ui.pairing, code)
        }
        assertTrue(h.connector.pairCalls.isEmpty())
        // Six digits, but no open offer: ignored as well.
        h.connector.pairingOpen = false
        advanceTimeBy(1_001)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        h.submit()
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        assertTrue(h.connector.pairCalls.isEmpty())
    }

    @Test fun aSecondCodeWhileOneIsTriedIsIgnored() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairLatencyMs = 1_000
        h.connector.pairOutcome = PairOutcome.WrongCode
        h.start()
        h.submit()
        h.submit("654321")
        advanceTimeBy(2_000)
        assertEquals(listOf(CODE), h.connector.pairCalls.map { it.second })
    }

    @Test fun theCodeTriesCounterRisesOncePerFinishedTry() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.start()
        assertEquals(0, h.ui.codeTries)
        for ((i, outcome) in listOf(PairOutcome.WrongCode, PairOutcome.Failed, PairOutcome.Closed).withIndex()) {
            h.connector.pairOutcome = outcome
            h.connector.pairLatencyMs = 300
            h.submit()
            assertEquals(PairingHint.Pairing, h.ui.pairing)
            assertEquals(i, h.ui.codeTries, "unchanged while the try is under way")
            advanceTimeBy(300)
            runCurrent()
            assertEquals(i + 1, h.ui.codeTries, outcome.toString())
        }
    }

    @Test fun aRightCodeCountsOnlyWhenTheConnectAfterItIsOver() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(pairingWith(PLAYER_ID, key = 7))
        h.start()
        h.submit()
        // Paired, the link being opened: still "Pairing…", and the entry has not been told to empty.
        assertEquals(PairingHint.Pairing, h.ui.pairing)
        assertEquals(0, h.ui.codeTries)
        h.link.push(PlayerState(volume = 4))
        runCurrent()
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.ui.codeTries)
        // Nothing raises it again as the link goes on or drops.
        h.link.close()
        runCurrent()
        assertEquals(1, h.ui.codeTries)
    }

    @Test fun aRightCodeWhoseConnectIsRefusedCountsOnceWhenTheEntryShowsAgain() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(pairingWith(PLAYER_ID, key = 7))
        h.connector.openError = NotPairedException()
        h.start()
        h.submit()
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        assertEquals(1, h.ui.codeTries)
        advanceTimeBy(10_001) // the retry is refused again: no second count
        assertEquals(1, h.ui.codeTries)
    }

    @Test fun stoppingWhileTheConnectAfterACodeRunsCountsOnce() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.Paired(pairingWith(PLAYER_ID, key = 7))
        h.connector.openHangs = true
        h.start()
        h.submit()
        assertEquals(0, h.ui.codeTries)
        h.vm.stop()
        runCurrent()
        assertEquals(1, h.ui.codeTries)
    }

    @Test fun anIgnoredCodeRaisesTheCounterOnlyWhenNothingIsUnderWay() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairLatencyMs = 1_000
        h.connector.pairOutcome = PairOutcome.WrongCode
        h.start()
        // Not six digits: no code at all.
        h.submit("12345")
        assertEquals(0, h.ui.codeTries)
        // A second code while one is tried: the running try owns the entry.
        h.submit()
        h.submit("654321")
        assertEquals(0, h.ui.codeTries)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, h.ui.codeTries)
        // Six digits with no offer open: the entry starts again at once.
        h.connector.pairingOpen = false
        advanceTimeBy(1_001)
        assertEquals(PairingHint.PairThisPhone, h.ui.pairing)
        h.submit()
        assertEquals(2, h.ui.codeTries)
    }

    @Test fun stoppingATryRaisesTheCounterAndItSurvivesTheRestart() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairHangs = true
        h.start()
        h.submit()
        assertEquals(0, h.ui.codeTries)
        h.vm.stop()
        runCurrent()
        assertEquals(1, h.ui.codeTries)
        h.start()
        advanceTimeBy(1_000)
        assertEquals(1, h.ui.codeTries)
    }

    @Test fun theOfferEndsAfterThreeMissedPingsAndTheSearchStartsOver() = runTest {
        val h = harness()
        h.connector.pairingOpen = true
        h.connector.pairOutcome = PairOutcome.WrongCode
        h.start()
        h.submit()
        assertEquals(CodeNote.NoMatch, h.ui.codeNote)
        h.connector.answering = emptySet()
        // Pings at 1, 2 and 3 s go unanswered, each within its second.
        advanceTimeBy(3_999)
        assertEquals(PairingHint.EnterCode, h.ui.pairing)
        advanceTimeBy(1)
        runCurrent()
        assertNull(h.ui.pairing)
        assertNull(h.ui.codeNote) // the note goes with the offer
        val pings = h.connector.pinged.size
        advanceTimeBy(1_000) // the ladder's first wait, then a new search
        runCurrent()
        assertTrue(h.connector.pinged.size > pings + 1)
        h.vm.submitCode(CODE) // nothing to pair with
        runCurrent()
        assertEquals(1, h.connector.pairCalls.size)
    }

    @Test fun aPlayerOfAnotherVersionIsAMismatch() = runTest {
        for (stored in listOf(pairingWith(PLAYER_ID), null)) {
            val h = harness(stored)
            h.connector.protocol = PROTOCOL_VERSION + 1
            h.connector.pairingOpen = true
            h.start()
            assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
            assertNull(h.ui.pairing)
            h.submit()
            advanceTimeBy(30_000)
            assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
            assertTrue(h.connector.opens.isEmpty())
            assertTrue(h.connector.pairCalls.isEmpty())
            h.vm.stop()
        }
    }
}
