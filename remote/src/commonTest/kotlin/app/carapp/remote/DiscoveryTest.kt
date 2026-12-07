package app.carapp.remote

import app.carapp.remote.net.Discovery
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscoveryTest {

    @Test fun lastHostAnswersWithoutSweep() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.4") }
        assertEquals("172.20.10.4", Discovery(connector).find("172.20.10.4"))
        assertEquals(listOf("172.20.10.4"), connector.pinged)
    }

    @Test fun staleLastHostFallsBackToSweep() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5") }
        assertEquals("172.20.10.5", Discovery(connector).find("172.20.10.4"))
        assertTrue(currentTime <= 2_200, "took $currentTime ms")
        assertEquals(700, currentTime)
    }

    @Test fun noLastHostSweepsAtOnce() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5") }
        assertEquals("172.20.10.5", Discovery(connector).find(null))
        assertTrue(currentTime <= 1_500, "took $currentTime ms")
    }

    @Test fun nobodyAnswers() = runTest {
        val connector = FakeConnector()
        assertNull(Discovery(connector).find("172.20.10.4"))
        assertEquals(700 + 1_500, currentTime)
        assertEquals(12, connector.pinged.count { it != "172.20.10.4" }) // the 13 hotspot hosts minus the one already tried
    }

    @Test fun firstAnswerCancelsTheRestOfTheSweep() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5"); pingLatencyMs = 40 }
        assertEquals("172.20.10.5", Discovery(connector).find(null))
        // Every other ping would have run until 1 500 ms; the sweep ended with the first answer.
        assertEquals(40, currentTime)
    }

    @Test fun lastHostInHostsIsNotPingedTwice() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.5") }
        Discovery(connector).find("172.20.10.9")
        assertEquals(1, connector.pinged.count { it == "172.20.10.9" })
    }

    @Test fun lastHostOutsideTheHotspotRangeIsTriedFirst() = runTest {
        val connector = FakeConnector().apply { answering = setOf("fe80::1%en0") }
        assertEquals("fe80::1%en0", Discovery(connector).find("fe80::1%en0"))
        assertEquals(listOf("fe80::1%en0"), connector.pinged)
    }

    @Test fun aSlowRememberedHostIsStillFoundWithinTheSweepWindow() = runTest {
        val connector = FakeConnector().apply { answering = setOf("172.20.10.4"); pingLatencyMs = 1_000 }
        assertEquals("172.20.10.4", Discovery(connector).find("172.20.10.4"))
        assertEquals(1_000, currentTime)
        // pinged once, and the sweep ran meanwhile
        assertEquals(1, connector.pinged.count { it == "172.20.10.4" })
        assertTrue(connector.pinged.size > 1)
    }

    @Test fun rememberedHostCompletingAtTheEdgeOfTheHeadStartIsNeverLost() = runTest {
        for (latency in listOf(699L, 700L, 701L)) {
            for (says in listOf(true, false)) {
                val connector = FakeConnector().apply {
                    answering = setOf("172.20.10.4")
                    pingLatencyMs = latency
                    answeringHostsSayNo = !says
                }
                val before = currentTime
                val found = Discovery(connector).find("172.20.10.4")
                assertEquals(if (says) "172.20.10.4" else null, found, "latency $latency says $says")
                assertTrue(currentTime - before <= 2_200, "latency $latency took ${currentTime - before} ms")
            }
        }
    }

    @Test fun findIsOverByTheBoundEvenIfNoPingEverCompletes() = runTest {
        val connector = FakeConnector().apply { pingsHang = true }
        assertNull(Discovery(connector).find("172.20.10.4"))
        assertEquals(2_200, currentTime)
        val before = currentTime
        assertNull(Discovery(connector).find(null))
        assertEquals(2_200, currentTime - before)
    }
}
