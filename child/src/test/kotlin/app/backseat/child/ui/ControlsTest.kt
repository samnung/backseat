package app.backseat.child.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ControlsTest {

    @Test fun formatsMinutesAndSeconds() {
        assertEquals("0:00", formatTime(0))
        assertEquals("0:09", formatTime(9_999))
        assertEquals("1:05", formatTime(65_000))
        assertEquals("59:59", formatTime(3_599_000))
    }

    @Test fun formatsHours() = assertEquals("1:02:03", formatTime(3_723_000))

    @Test fun negativeTimeIsZero() = assertEquals("0:00", formatTime(-5_000))

    @Test fun stepsOfOneDragAddUpToTheDistance() {
        val drag = LevelDrag(start = 5)
        val steps = listOf(6, 7, 9, 8).map { drag.stepTo(it) }
        assertEquals(listOf(1, 1, 2, -1), steps)
        assertEquals(3, steps.sum())
        assertEquals(8, drag.target)
    }

    @Test fun noStepWhenTheLevelIsUnchanged() {
        val drag = LevelDrag(start = 3)
        assertEquals(0, drag.stepTo(3))
    }
}
