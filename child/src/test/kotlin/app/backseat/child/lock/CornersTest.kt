package app.backseat.child.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CornersTest {

    private fun corner(x: Float, y: Float) = Corners.isCorner(x, y, width = 1000f, height = 500f, cornerPx = 100f)

    /** Corner areas 100 tall and 300 wide, as when they reach past the side inset. */
    private fun wideCorner(x: Float, y: Float) =
        Corners.isCorner(x, y, width = 1000f, height = 500f, cornerPx = 100f, cornerWidthPx = 300f)

    @Test fun fourCornersCount() {
        assertTrue(corner(10f, 10f))
        assertTrue(corner(990f, 10f))
        assertTrue(corner(10f, 490f))
        assertTrue(corner(990f, 490f))
    }

    @Test fun middleAndEdgesDoNot() {
        assertFalse(corner(500f, 250f))
        assertFalse(corner(500f, 10f))
        assertFalse(corner(10f, 250f))
    }

    @Test fun squareCornerEndsAtCornerPx() {
        assertTrue(corner(99f, 99f))
        assertFalse(corner(101f, 10f))
        assertFalse(corner(10f, 101f))
        assertFalse(corner(899f, 490f))
        assertFalse(corner(990f, 399f))
    }

    @Test fun wideCornerReachesPastTheInset() {
        // Inside the wide area but outside a 100 square: a zip tie may cover the square.
        assertTrue(wideCorner(250f, 10f))
        assertTrue(wideCorner(750f, 10f))
        assertTrue(wideCorner(250f, 490f))
        assertTrue(wideCorner(750f, 490f))
        assertTrue(wideCorner(5f, 5f))
        assertTrue(wideCorner(995f, 495f))
    }

    @Test fun wideCornerKeepsItsHeightAndWidth() {
        assertFalse(wideCorner(250f, 150f)) // below the area
        assertFalse(wideCorner(750f, 350f)) // above the bottom area
        assertFalse(wideCorner(350f, 10f)) // past the width
        assertFalse(wideCorner(650f, 490f))
        assertFalse(wideCorner(500f, 10f))
        assertFalse(wideCorner(10f, 250f))
    }
}
