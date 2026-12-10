package app.backseat.remote.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchPlanTest {

    @Test fun theOverrideCountsOnlyInADebuggableBuild() {
        assertEquals("10.0.2.2", developmentHost("10.0.2.2", debuggable = true))
        assertNull(developmentHost("10.0.2.2", debuggable = false))
    }

    @Test fun aBlankOrMissingOverrideIsNone() {
        assertNull(developmentHost(null, debuggable = true))
        assertNull(developmentHost("", debuggable = true))
        assertNull(developmentHost("   ", debuggable = true))
        assertEquals("10.0.2.2", developmentHost("  10.0.2.2 \n", debuggable = true))
    }

    @Test fun withoutAnOverrideTheSweepIsReadAfreshEachTimeAndEverythingRuns() {
        var networks = listOf("a")
        val plan = searchPlan(override = null, sweep = { networks })
        assertTrue(plan.browse)
        assertTrue(plan.bluetooth)
        assertEquals(listOf("a"), plan.hosts())
        networks = listOf("a", "b")
        assertEquals(listOf("a", "b"), plan.hosts())
    }

    @Test fun withAnOverrideItIsTheOnlyHostAndNothingElseRuns() {
        var sweeps = 0
        val plan = searchPlan(override = "10.0.2.2", sweep = { sweeps++; listOf("a") })
        assertEquals(listOf("10.0.2.2"), plan.hosts())
        assertFalse(plan.browse)
        assertFalse(plan.bluetooth)
        assertEquals(0, sweeps) // the phone's networks are not even read
    }
}
