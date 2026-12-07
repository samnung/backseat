package app.carapp.child.lock

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelaunchScheduleTest {

    private val locked = MutableStateFlow(true)

    /** Virtual times at which the activity was started again. */
    private val relaunches = mutableListOf<Long>()

    private fun TestScope.schedule(): RelaunchSchedule {
        val schedule = RelaunchSchedule(backgroundScope, locked, relaunch = { relaunches += currentTime })
        runCurrent()
        return schedule
    }

    private fun TestScope.at(time: Long) {
        advanceTimeBy(time - currentTime)
        runCurrent()
    }

    @Test fun lockedAndLeftRelaunchesAfter300AndThenEvery700() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(299)
        assertTrue(relaunches.isEmpty())
        at(300)
        assertEquals(listOf(300L), relaunches)
        at(999)
        assertEquals(listOf(300L), relaunches)
        at(1_000)
        at(1_700)
        at(2_400)
        assertEquals(listOf(300L, 1_000L, 1_700L, 2_400L), relaunches)
    }

    @Test fun nothingWhenNotLocked() = runTest {
        locked.value = false
        val schedule = schedule()
        schedule.activityLeft()
        at(10_000)
        assertTrue(relaunches.isEmpty())
    }

    @Test fun resumedStopsIt() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(1_000)
        assertEquals(listOf(300L, 1_000L), relaunches)
        schedule.activityBack()
        at(10_000)
        assertEquals(listOf(300L, 1_000L), relaunches)
    }

    @Test fun resumedBeforeTheFirstRelaunchMeansNone() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(200)
        schedule.activityBack()
        at(10_000)
        assertTrue(relaunches.isEmpty())
    }

    @Test fun unlockWhileRunningStopsIt() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(1_000)
        locked.value = false
        runCurrent()
        at(10_000)
        assertEquals(listOf(300L, 1_000L), relaunches)
        // Locking again does not bring back the old schedule.
        locked.value = true
        at(20_000)
        assertEquals(listOf(300L, 1_000L), relaunches)
    }

    @Test fun toldTwiceGivesOneSchedule() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(200)
        schedule.activityLeft() // focus lost, then stopped
        at(1_000)
        schedule.activityLeft()
        at(1_700)
        assertEquals(listOf(300L, 1_000L, 1_700L), relaunches)
    }

    @Test fun leftAgainAfterResumedStartsAFreshSchedule() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(300)
        schedule.activityBack()
        at(5_000)
        schedule.activityLeft()
        at(5_299)
        assertEquals(listOf(300L), relaunches)
        at(5_300)
        at(6_000)
        assertEquals(listOf(300L, 5_300L, 6_000L), relaunches)
    }

    @Test fun aRelaunchThatThrowsDoesNotEndTheSchedule() = runTest {
        var calls = 0
        val schedule = RelaunchSchedule(backgroundScope, locked, relaunch = {
            calls++
            if (calls == 1) throw IllegalStateException("not allowed")
        })
        runCurrent()
        schedule.activityLeft()
        at(1_000)
        assertEquals(2, calls)
    }
}
