package app.backseat.child.lock

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelaunchScheduleTest {

    private val locked = MutableStateFlow(true)

    /** Virtual times at which the activity was started again. */
    private val relaunches = mutableListOf<Long>()

    /** Virtual times and try counts at which the schedule reported that the app is still away. */
    private val stillAway = mutableListOf<Pair<Long, Int>>()

    /** The schedule's own scope; its children are the lock collector and, while one runs, the relaunch timer. */
    private lateinit var scheduleJob: Job

    private fun TestScope.schedule(screenOn: Boolean = true): RelaunchSchedule {
        scheduleJob = Job(backgroundScope.coroutineContext[Job])
        val schedule = RelaunchSchedule(
            backgroundScope + scheduleJob,
            locked,
            relaunch = { relaunches += currentTime },
            onStillAway = { stillAway += currentTime to it },
            screenOn = screenOn,
        )
        runCurrent()
        return schedule
    }

    /**
     * True when no relaunch timer is running: the schedule's scope holds nothing but the lock collector.
     * (Advancing the clock cannot tell: timers in `backgroundScope` do not count as pending work.)
     */
    private fun TestScope.noTimers(): Boolean {
        runCurrent() // a cancelled timer finishes
        return scheduleJob.children.count() == 1
    }

    private fun TestScope.setLocked(value: Boolean) {
        locked.value = value
        runCurrent()
    }

    private fun TestScope.at(time: Long) {
        advanceTimeBy(time - currentTime)
        runCurrent()
    }

    @Test fun noTimersSeesARunningSchedule() = runTest {
        // The helper must be able to fail: while a schedule runs, it says so.
        val schedule = schedule()
        assertTrue(noTimers())
        schedule.activityLeft()
        assertFalse(noTimers())
        at(5_000)
        assertFalse(noTimers()) // the slow phase waits too
        schedule.activityBack()
        assertTrue(noTimers())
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
        setLocked(false)
        assertTrue(noTimers())
        assertEquals(listOf(300L, 1_000L), relaunches)
    }

    @Test fun lockedWhileAwayBringsItBack() = runTest {
        locked.value = false
        val schedule = schedule()
        schedule.activityLeft() // Recents, another app, or the shade, while unlocked
        at(5_000)
        setLocked(true)
        at(5_299)
        assertTrue(relaunches.isEmpty())
        at(5_300)
        at(6_000)
        assertEquals(listOf(5_300L, 6_000L), relaunches)
    }

    @Test fun unlockedThenRelockedWhileAwayResumesRelaunching() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(1_200)
        setLocked(false)
        at(3_000)
        assertEquals(listOf(300L, 1_000L), relaunches)
        setLocked(true)
        at(3_300)
        at(4_000)
        assertEquals(listOf(300L, 1_000L, 3_300L, 4_000L), relaunches)
    }

    @Test fun awayWhileUnlockedCostsNothing() = runTest {
        locked.value = false
        val schedule = schedule()
        schedule.activityLeft()
        assertTrue(noTimers())
        at(3_600_000)
        assertTrue(relaunches.isEmpty())
        assertTrue(stillAway.isEmpty())
        setLocked(true)
        at(3_600_299)
        assertTrue(relaunches.isEmpty())
        at(3_600_300)
        assertEquals(listOf(3_600_300L), relaunches)
    }

    @Test fun backsOffAfterFiveTriesAndSaysSoOnce() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(3_799)
        assertEquals(listOf(300L, 1_000L, 1_700L, 2_400L, 3_100L), relaunches)
        assertTrue(stillAway.isEmpty())
        at(3_800)
        assertEquals(listOf(3_800L to 5), stillAway)
        at(8_099)
        assertEquals(5, relaunches.size)
        at(8_100)
        at(13_100)
        at(18_100)
        assertEquals(listOf(300L, 1_000L, 1_700L, 2_400L, 3_100L, 8_100L, 13_100L, 18_100L), relaunches)
        at(60_000)
        assertEquals(1, stillAway.size)
        assertEquals(16, relaunches.size) // 5 fast, then 8 100, 13 100, ... 58 100
    }

    @Test fun backOffStartsAgainWhenTheAppIsBackAndLeftAgain() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(9_000) // in the slow phase
        schedule.activityBack()
        at(10_000)
        relaunches.clear()
        schedule.activityLeft()
        at(10_300)
        at(11_000)
        assertEquals(listOf(10_300L, 11_000L), relaunches)
        at(13_800)
        assertEquals(listOf(3_800L to 5, 13_800L to 5), stillAway) // once for each time away
    }

    @Test fun lockArrivingWhileAwayStartsTheFastPhaseAgainWithoutASecondWarning() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(9_000) // slow phase, warned at 3 800
        setLocked(false)
        at(9_500)
        relaunches.clear()
        setLocked(true)
        at(9_800)
        at(10_500)
        assertEquals(listOf(9_800L, 10_500L), relaunches)
        at(20_000)
        assertEquals(listOf(3_800L to 5), stillAway)
    }

    @Test fun screenOffPausesAndScreenOnStartsAgain() = runTest {
        val schedule = schedule()
        schedule.activityLeft()
        at(1_200)
        schedule.screenChanged(on = false)
        runCurrent()
        assertTrue(noTimers())
        at(600_000)
        assertEquals(listOf(300L, 1_000L), relaunches)
        schedule.screenChanged(on = true)
        runCurrent()
        at(600_299)
        assertEquals(2, relaunches.size)
        at(600_300)
        at(601_000)
        assertEquals(listOf(300L, 1_000L, 600_300L, 601_000L), relaunches)
    }

    @Test fun leftWhileTheScreenIsOffWaitsForIt() = runTest {
        val schedule = schedule(screenOn = false)
        schedule.activityLeft()
        assertTrue(noTimers())
        at(50_000)
        assertTrue(relaunches.isEmpty())
        schedule.screenChanged(on = true)
        runCurrent()
        at(50_300)
        assertEquals(listOf(50_300L), relaunches)
    }

    @Test fun screenOnWhileUnlockedOrBackDoesNothing() = runTest {
        locked.value = false
        val schedule = schedule(screenOn = false)
        schedule.activityLeft()
        schedule.screenChanged(on = true)
        runCurrent()
        assertTrue(noTimers())
        setLocked(true)
        schedule.activityBack()
        runCurrent()
        schedule.screenChanged(on = false)
        schedule.screenChanged(on = true)
        runCurrent()
        assertTrue(noTimers())
        assertTrue(relaunches.isEmpty())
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
