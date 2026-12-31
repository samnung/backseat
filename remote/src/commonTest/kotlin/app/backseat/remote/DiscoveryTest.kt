package app.backseat.remote

import app.backseat.remote.net.Discovery
import app.backseat.remote.net.InterfaceAddress
import app.backseat.remote.net.ServiceBrowser
import app.backseat.remote.net.sweepHosts
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoveryTest {

    @Test fun lastHostAnswersWithoutSweep() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.4") }
        assertEquals("172.20.10.4", Discovery(connector).find("172.20.10.4", null)?.host)
        assertEquals(listOf("172.20.10.4"), connector.pinged)
    }

    @Test fun staleLastHostFallsBackToSweep() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5") }
        assertEquals("172.20.10.5", Discovery(connector).find("172.20.10.4", null)?.host)
        assertTrue(currentTime <= 2_200, "took $currentTime ms")
        assertEquals(150, currentTime)
    }

    @Test fun noLastHostSweepsAtOnce() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5") }
        assertEquals("172.20.10.5", Discovery(connector).find(null, null)?.host)
        assertTrue(currentTime <= 1_500, "took $currentTime ms")
    }

    @Test fun nobodyAnswers() = runTest {
        val connector = FakeConnector()
        assertNull(Discovery(connector).find("172.20.10.4", null)?.host)
        // No browser: over when the last sweep ping times out, which is sooner than the bound.
        assertEquals(150 + 1_500, currentTime)
        assertEquals(12, connector.pinged.count { it != "172.20.10.4" }) // the 13 hotspot hosts minus the one already tried
    }

    @Test fun firstAnswerCancelsTheRestOfTheSweep() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5"); pingLatencyMs = 40 }
        assertEquals("172.20.10.5", Discovery(connector).find(null, null)?.host)
        // Every other ping would have run until 1 500 ms; the sweep ended with the first answer.
        assertEquals(40, currentTime)
    }

    @Test fun lastHostInHostsIsNotPingedTwice() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5") }
        Discovery(connector).find("172.20.10.9", null)?.host
        assertEquals(1, connector.pinged.count { it == "172.20.10.9" })
    }

    @Test fun lastHostOutsideTheHotspotRangeIsTriedFirst() = runTest {
        val connector = FakeConnector().apply { answering = setOf("fe80::1%en0") }
        assertEquals("fe80::1%en0", Discovery(connector).find("fe80::1%en0", null)?.host)
        assertEquals(listOf("fe80::1%en0"), connector.pinged)
    }

    @Test fun aSlowRememberedHostIsStillFoundWithinTheSweepWindow() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.4"); pingLatencyMs = 1_000 }
        assertEquals("172.20.10.4", Discovery(connector).find("172.20.10.4", null)?.host)
        assertEquals(1_000, currentTime)
        // pinged once, and the sweep ran meanwhile
        assertEquals(1, connector.pinged.count { it == "172.20.10.4" })
        assertTrue(connector.pinged.size > 1)
    }

    @Test fun rememberedHostCompletingAtTheEdgeOfTheHeadStartIsNeverLost() = runTest {
        for (latency in listOf(149L, 150L, 151L)) {
            for (says in listOf(true, false)) {
                val connector = FakeConnector().apply {
                    answering = setOf("172.20.10.4")
                    pingLatencyMs = latency
                    answeringHostsSayNo = !says
                }
                val before = currentTime
                val found = Discovery(connector).find("172.20.10.4", null)?.host
                assertEquals(if (says) "172.20.10.4" else null, found, "latency $latency says $says")
                assertTrue(currentTime - before <= 2_200, "latency $latency took ${currentTime - before} ms")
            }
        }
    }

    @Test fun findIsOverByTheBoundEvenIfNoPingEverCompletes() = runTest {
        val connector = FakeConnector().apply { pingsHang = true }
        assertNull(Discovery(connector).find("172.20.10.4", null)?.host)
        assertEquals(2_200, currentTime)
        val before = currentTime
        assertNull(Discovery(connector).find(null, null)?.host)
        assertEquals(2_200, currentTime - before)
    }

    @Test fun theAnswerCarriesThePlayersPing() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5"); pairingOpen = true }
        val found = Discovery(connector).find(null, null)!!
        assertEquals("172.20.10.5", found.host)
        assertEquals(PLAYER_ID, found.info.player)
        assertTrue(found.info.pairing)
    }

    // --- Two players in reach: mine wins ---

    @Test fun myPlayerWinsOverAnotherThatAnswersFirst() = runTest {
        val mine = "172.20.10.7"
        val other = "172.20.10.3"
        val connector = FakeConnector().apply {
            answering = setOf(mine, other)
            playerOf = mapOf(other to OTHER_PLAYER_ID)
            latencyOf = mapOf(other to 10L, mine to 80L)
        }
        val found = Discovery(connector).find(null, PLAYER_ID)!!
        assertEquals(mine, found.host)
        assertEquals(PLAYER_ID, found.info.player)
        assertEquals(80, currentTime) // taken as it came, without waiting for the rest of the sweep

        // The other one remembered, and answering in its head start: not taken; the sweep starts at once.
        val before = currentTime
        assertEquals(mine, Discovery(connector).find(other, PLAYER_ID)?.host)
        assertEquals(10 + 80, currentTime - before)

        // Without a player to look for, the first answer wins, as before.
        val start = currentTime
        assertEquals(other, Discovery(connector).find(null, null)?.host)
        assertEquals(10, currentTime - start)
    }

    @Test fun anotherPlayerIsReturnedOnlyWhenMineDoesNotAnswer() = runTest {
        val other = "172.20.10.3"
        val connector = FakeConnector().apply {
            answering = setOf(other)
            player = OTHER_PLAYER_ID
            latencyOf = mapOf(other to 10L)
        }
        val found = Discovery(connector).find(null, PLAYER_ID)!!
        assertEquals(other, found.host)
        assertEquals(OTHER_PLAYER_ID, found.info.player)
        assertEquals(1_500, currentTime) // only when the search has ended without mine

        // With a browser that never ends: at the overall bound.
        val before = currentTime
        val browser = FakeServiceBrowser(end = FakeServiceBrowser.End.Hang)
        assertEquals(other, Discovery(connector, browser = browser).find(null, PLAYER_ID)?.host)
        assertEquals(2_200, currentTime - before)

        // The first other answer is the one returned.
        val two = FakeConnector().apply {
            answering = setOf(other, "172.20.10.9")
            player = OTHER_PLAYER_ID
            latencyOf = mapOf(other to 10L, "172.20.10.9" to 5L)
        }
        assertEquals("172.20.10.9", Discovery(two).find(null, PLAYER_ID)?.host)
    }

    // --- Bonjour ---

    @Test fun browserHostWinsWhenNoSweepHostAnswers() = runTest {
        val connector = FakeConnector().apply { answering = setOf(HOME); latencyOf = mapOf(HOME to 50L) }
        val browser = FakeServiceBrowser(found = listOf(300L to HOME), clock = { testScheduler.currentTime })
        assertEquals(HOME, Discovery(connector, browser = browser).find(null, null)?.host)
        assertEquals(350, currentTime)
        assertEquals(listOf(0L), browser.collectedAt)

        // With a remembered host that does not answer, the browse starts after its head start.
        val before = currentTime
        val browser2 = FakeServiceBrowser(found = listOf(300L to HOME), clock = { testScheduler.currentTime })
        assertEquals(HOME, Discovery(connector, browser = browser2).find("172.20.10.4", null)?.host)
        assertEquals(150 + 300 + 50, currentTime - before)
        assertEquals(listOf(before + 150), browser2.collectedAt)
    }

    @Test fun sweepStillWinsOnTheHotspot() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.2"); latencyOf = mapOf("172.20.10.2" to 80L) }
        val browser = FakeServiceBrowser(end = FakeServiceBrowser.End.Hang)
        assertEquals("172.20.10.2", Discovery(connector, browser = browser).find(null, null)?.host)
        assertEquals(80, currentTime)
        assertEquals(13, connector.pinged.size) // the sweep, nothing else

        val before = currentTime
        assertEquals("172.20.10.2", Discovery(connector, browser = browser).find("172.20.10.2", null)?.host)
        assertEquals(80, currentTime - before) // the remembered host, as before
    }

    @Test fun rememberedHostWinsWithoutAnySweepOrBrowse() = runTest {
        val connector = FakeConnector().apply { answering = setOf(HOME); latencyOf = mapOf(HOME to 50L) }
        val browser = FakeServiceBrowser(found = listOf(0L to "172.20.10.2"))
        assertEquals(HOME, Discovery(connector, browser = browser).find(HOME, null)?.host)
        assertEquals(50, currentTime)
        assertEquals(listOf(HOME), connector.pinged)
        assertEquals(emptyList(), browser.collectedAt)
    }

    @Test fun wrongRememberedHostDelaysTheSweepByAtMost150ms() = runTest {
        // Back on the hotspot, remembering the home Wi-Fi address, which is silent there.
        val connector = FakeConnector().apply { answering = setOf("172.20.10.2"); latencyOf = mapOf("172.20.10.2" to 80L) }
        val browser = FakeServiceBrowser(clock = { testScheduler.currentTime })
        assertEquals("172.20.10.2", Discovery(connector, browser = browser).find(HOME, null)?.host)
        assertEquals(150 + 80, currentTime)
        assertEquals(listOf(150L), browser.collectedAt)

        // A remembered host that refuses at once does not even cost the 150 ms.
        val refusing = FakeConnector().apply {
            answering = setOf(HOME, "172.20.10.2")
            sayingNo = setOf(HOME)
            latencyOf = mapOf(HOME to 10L, "172.20.10.2" to 80L)
        }
        val before = currentTime
        assertEquals("172.20.10.2", Discovery(refusing, browser = browser).find(HOME, null)?.host)
        assertEquals(10 + 80, currentTime - before)
    }

    @Test fun browserThatThrowsIsIgnored() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.2"); latencyOf = mapOf("172.20.10.2" to 80L) }
        val throwsAtOnce = FakeServiceBrowser(end = FakeServiceBrowser.End.Throw)
        assertEquals("172.20.10.2", Discovery(connector, browser = throwsAtOnce).find(null, null)?.host)
        assertEquals(80, currentTime)

        var before = currentTime
        val cannotStart = ServiceBrowser { throw IllegalStateException("no browsing here") }
        assertEquals("172.20.10.2", Discovery(connector, browser = cannotStart).find(HOME, null)?.host)
        assertEquals(150 + 80, currentTime - before)

        // Nobody answers: over exactly when it would be without a browser.
        before = currentTime
        assertNull(Discovery(FakeConnector(), browser = throwsAtOnce).find(null, null)?.host)
        assertEquals(1_500, currentTime - before)

        // A host found before the browser failed is still pinged to the end.
        before = currentTime
        val home = FakeConnector().apply { answering = setOf(HOME); latencyOf = mapOf(HOME to 50L) }
        val throwsLater = FakeServiceBrowser(found = listOf(100L to HOME), end = FakeServiceBrowser.End.Throw)
        assertEquals(HOME, Discovery(home, browser = throwsLater).find(null, null)?.host)
        assertEquals(100 + 50, currentTime - before)
    }

    @Test fun browserThatNeverCompletesIsCancelledWhenFindEnds() = runTest {
        // On a winner.
        val connector = FakeConnector().apply { answering = setOf("172.20.10.2"); latencyOf = mapOf("172.20.10.2" to 80L) }
        val browser = FakeServiceBrowser(found = listOf(10L to HOME), end = FakeServiceBrowser.End.Hang)
        assertEquals("172.20.10.2", Discovery(connector, browser = browser).find(null, null)?.host)
        assertEquals(80, currentTime)
        assertFalse(browser.collecting)
        assertEquals(1, browser.cancellations)

        // At the bound.
        val before = currentTime
        val silent = FakeServiceBrowser(end = FakeServiceBrowser.End.Hang)
        assertNull(Discovery(FakeConnector(), browser = silent).find(HOME, null)?.host)
        assertEquals(2_200, currentTime - before)
        assertFalse(silent.collecting)
        assertEquals(1, silent.cancellations)
    }

    @Test fun duplicateAndRememberedHostsFromTheBrowserArePingedOnce() = runTest {
        val other = "192.168.1.131"
        val connector = FakeConnector().apply { answering = setOf(other); latencyOf = mapOf(other to 100L) }
        val browser = FakeServiceBrowser(
            found = listOf(0L to HOME, 0L to "172.20.10.3", 0L to other, 10L to other, 20L to HOME),
        )
        assertEquals(other, Discovery(connector, browser = browser).find(HOME, null)?.host)
        assertEquals(150 + 100, currentTime)
        assertEquals(1, connector.pinged.count { it == HOME })
        assertEquals(1, connector.pinged.count { it == "172.20.10.3" })
        assertEquals(1, connector.pinged.count { it == other })
        assertEquals(1 + 13 + 1, connector.pinged.size) // the remembered host, the sweep, and `other`
    }

    @Test fun nothingAnywhereReturnsNullAtTheBound() = runTest {
        val connector = FakeConnector()
        val browser = FakeServiceBrowser(end = FakeServiceBrowser.End.Hang)
        assertNull(Discovery(connector, browser = browser).find(HOME, null)?.host)
        assertEquals(2_200, currentTime)
        var before = currentTime
        assertNull(Discovery(connector, browser = browser).find(null, null)?.host)
        assertEquals(2_200, currentTime - before)

        // A late Bonjour answer is still taken up to the bound, never after it.
        before = currentTime
        val late = FakeConnector().apply { answering = setOf(HOME); latencyOf = mapOf(HOME to 50L) }
        val atTheEdge = FakeServiceBrowser(found = listOf(2_100L to HOME))
        assertEquals(HOME, Discovery(late, browser = atTheEdge).find(null, null)?.host)
        assertEquals(2_150, currentTime - before)
        before = currentTime
        val tooLate = FakeServiceBrowser(found = listOf(2_180L to HOME))
        assertNull(Discovery(late, browser = tooLate).find(null, null)?.host)
        assertEquals(2_200, currentTime - before)
        assertFalse(tooLate.collecting)
    }

    // --- A sweep list read at every search (Android: the phone's own networks) ---

    @Test fun theSweepListIsReadAtEverySearch() = runTest {
        var hosts = listOf("172.20.10.2")
        var reads = 0
        val connector = FakeConnector().apply { answering = setOf("192.168.1.9") }
        val discovery = Discovery(connector, sweep = { reads++; hosts })
        assertNull(discovery.find(null, null)?.host)
        assertEquals(1, reads)
        hosts = listOf("172.20.10.2", "192.168.1.9") // the phone joined the home Wi-Fi meanwhile
        assertEquals("192.168.1.9", discovery.find(null, null)?.host)
        assertEquals(2, reads)
    }

    @Test fun theSweepListIsNotReadWhenTheRememberedHostAnswersInItsHeadStart() = runTest {
        var reads = 0
        val connector = FakeConnector().apply { answering = setOf(HOME); latencyOf = mapOf(HOME to 50L) }
        assertEquals(HOME, Discovery(connector, sweep = { reads++; LARGEST_SWEEP }).find(HOME, null)?.host)
        assertEquals(0, reads)
        assertEquals(listOf(HOME), connector.pinged)
    }

    @Test fun theBoundsHoldWithTheLargestSweep() = runTest {
        assertEquals(13 + 2 * 253, LARGEST_SWEEP.size)

        // Nobody answers: over when the sweep's pings time out, each host pinged once.
        val silent = FakeConnector()
        assertNull(Discovery(silent, sweep = { LARGEST_SWEEP }).find(null, null)?.host)
        assertEquals(1_500, currentTime)
        assertEquals(LARGEST_SWEEP.size, silent.pinged.size)
        assertEquals(LARGEST_SWEEP.toSet(), silent.pinged.toSet())

        // With a remembered host that is silent: its head start, then the same.
        var before = currentTime
        val remembered = FakeConnector()
        assertNull(Discovery(remembered, sweep = { LARGEST_SWEEP }).find(HOME, null)?.host)
        assertEquals(150 + 1_500, currentTime - before)
        assertTrue(HOME in LARGEST_SWEEP)
        assertEquals(LARGEST_SWEEP.size, remembered.pinged.size) // the remembered host is not pinged twice

        // The first answer ends the rest at once.
        before = currentTime
        val found = FakeConnector().apply { answering = setOf("192.168.49.200"); pingLatencyMs = 40 }
        assertEquals("192.168.49.200", Discovery(found, sweep = { LARGEST_SWEEP }).find(null, null)?.host)
        assertEquals(40, currentTime - before)

        // Pings that never complete and a browser that never ends: the overall bound.
        before = currentTime
        val hanging = FakeConnector().apply { pingsHang = true }
        val browser = FakeServiceBrowser(end = FakeServiceBrowser.End.Hang)
        assertNull(Discovery(hanging, sweep = { LARGEST_SWEEP }, browser = browser).find(HOME, null)?.host)
        assertEquals(2_200, currentTime - before)
        assertFalse(browser.collecting)
    }

    private companion object {
        const val HOME = "192.168.1.130"

        /** Two /24 networks (Wi-Fi and the phone's own hotspot) and the iPhone hotspot range. */
        val LARGEST_SWEEP = sweepHosts(
            listOf(InterfaceAddress("192.168.1.37", 24), InterfaceAddress("192.168.49.1", 24)),
        )
    }
}
