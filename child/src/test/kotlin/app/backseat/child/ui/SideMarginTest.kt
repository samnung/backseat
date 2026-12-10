package app.backseat.child.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SideMarginTest {

    @Test fun stepsAre24Apart() {
        assertEquals(listOf(0, 24, 48, 72, 96, 120, 144), SideMargin.STEPS_DP)
        assertEquals(96, SideMargin.DEFAULT_DP)
    }

    @Test fun plusAndMinusStep() {
        assertEquals(120, SideMargin.larger(96))
        assertEquals(72, SideMargin.smaller(96))
        assertEquals(24, SideMargin.larger(0))
        assertEquals(120, SideMargin.smaller(144))
    }

    @Test fun stopsAtTheEnds() {
        assertEquals(144, SideMargin.larger(144))
        assertEquals(0, SideMargin.smaller(0))
    }

    @Test fun valueOffTheStepsGoesToTheNextStepEachWay() {
        assertEquals(72, SideMargin.larger(50))
        assertEquals(48, SideMargin.smaller(50))
        assertEquals(144, SideMargin.larger(500))
        assertEquals(144, SideMargin.smaller(500))
        assertEquals(0, SideMargin.smaller(-10))
        assertEquals(0, SideMargin.larger(-10))
    }

    @Test fun storedValueIsKeptInRange() {
        assertEquals(96, SideMargin.inRange(96))
        assertEquals(50, SideMargin.inRange(50))
        assertEquals(144, SideMargin.inRange(500))
        assertEquals(0, SideMargin.inRange(-3))
    }
}
