package app.backseat.child.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CornerHoldTest {

    /** The left 100 x 100 corner of a 1000 x 500 screen counts. */
    private val hold = CornerHold { x, y -> x < 100f && y < 100f }

    private val inCorner = Point(10f, 10f)
    private val alsoInCorner = Point(40f, 60f)
    private val middle = Point(500f, 250f)

    @Test fun oneFingerHeldInACornerIsDueAfterTheHoldTime() {
        hold.onPointers(listOf(inCorner), now = 1_000)
        assertEquals(CORNER_HOLD_MS, hold.remainingMs(now = 1_000))
        assertFalse(hold.isDue(now = 1_000 + CORNER_HOLD_MS - 1))
        assertEquals(1L, hold.remainingMs(now = 1_000 + CORNER_HOLD_MS - 1))
        assertTrue(hold.isDue(now = 1_000 + CORNER_HOLD_MS))
    }

    @Test fun movingInsideTheCornerKeepsTheHold() {
        hold.onPointers(listOf(inCorner), now = 0)
        hold.onPointers(listOf(alsoInCorner), now = 2_000)
        assertTrue(hold.isDue(now = CORNER_HOLD_MS))
    }

    @Test fun liftingRestartsTheHold() {
        hold.onPointers(listOf(inCorner), now = 0)
        hold.onPointers(emptyList(), now = 2_000)
        assertNull(hold.remainingMs(now = 2_000))
        assertFalse(hold.isDue(now = 5_000))
        hold.onPointers(listOf(inCorner), now = 2_500)
        assertFalse(hold.isDue(now = 2_500 + CORNER_HOLD_MS - 1))
        assertTrue(hold.isDue(now = 2_500 + CORNER_HOLD_MS))
    }

    @Test fun movingOutRestartsTheHold() {
        hold.onPointers(listOf(inCorner), now = 0)
        hold.onPointers(listOf(middle), now = 2_000)
        assertFalse(hold.isDue(now = 5_000))
        hold.onPointers(listOf(inCorner), now = 2_100) // the same finger comes back
        assertFalse(hold.isDue(now = 2_100 + CORNER_HOLD_MS - 1))
        assertTrue(hold.isDue(now = 2_100 + CORNER_HOLD_MS))
    }

    @Test fun aFingerOutsideNeverCounts() {
        hold.onPointers(listOf(middle), now = 0)
        assertNull(hold.remainingMs(now = 0))
        assertFalse(hold.isDue(now = 60_000))
    }

    @Test fun twoFingersNeverCount() {
        hold.onPointers(listOf(inCorner, middle), now = 0)
        assertFalse(hold.isDue(now = 10_000))
        hold.onPointers(listOf(inCorner, alsoInCorner), now = 0)
        assertFalse(hold.isDue(now = 10_000))
    }

    @Test fun aSecondFingerCancelsAHold() {
        hold.onPointers(listOf(inCorner), now = 0)
        hold.onPointers(listOf(inCorner, middle), now = 1_000)
        assertFalse(hold.isDue(now = 10_000))
    }

    @Test fun afterSeveralFingersNothingCountsUntilAllAreLifted() {
        // A whole hand; then all fingers but the one in the corner come off.
        hold.onPointers(listOf(inCorner, middle, Point(600f, 300f)), now = 0)
        hold.onPointers(listOf(inCorner), now = 100)
        assertNull(hold.remainingMs(now = 100))
        assertFalse(hold.isDue(now = 100 + CORNER_HOLD_MS))
        hold.onPointers(emptyList(), now = 4_000)
        hold.onPointers(listOf(inCorner), now = 4_100)
        assertTrue(hold.isDue(now = 4_100 + CORNER_HOLD_MS))
    }

    @Test fun resetEndsTheHoldUntilAllFingersAreLifted() {
        hold.onPointers(listOf(inCorner), now = 0)
        hold.reset()
        hold.onPointers(listOf(inCorner), now = 100) // still the same finger
        assertFalse(hold.isDue(now = 100 + CORNER_HOLD_MS))
        hold.onPointers(emptyList(), now = 200)
        hold.onPointers(listOf(inCorner), now = 300)
        assertTrue(hold.isDue(now = 300 + CORNER_HOLD_MS))
    }
}
