package app.backseat.child.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedRotationTest {

    // android.view.Surface numbering: 0 and 2 are portrait, 1 and 3 landscape.
    private val r0 = 0
    private val r90 = 1
    private val r180 = 2
    private val r270 = 3

    @Test fun aLandscapeDisplayIsUsedAsItIs() {
        assertEquals(r90, feedRotation(current = r90, lastLandscape = r270))
        assertEquals(r270, feedRotation(current = r270, lastLandscape = r90))
        assertEquals(r270, feedRotation(current = r270, lastLandscape = null))
    }

    @Test fun aPortraitDisplayFallsBackToTheLastLandscapeSeen() {
        assertEquals(r270, feedRotation(current = r0, lastLandscape = r270))
        assertEquals(r90, feedRotation(current = r180, lastLandscape = r90))
    }

    @Test fun withNoLandscapeEverSeenTheUsualLandscapeIsUsed() {
        assertEquals(r90, feedRotation(current = r0, lastLandscape = null))
        assertEquals(r90, feedRotation(current = r180, lastLandscape = null))
    }

    @Test fun onlyLandscapeRotationsAreRemembered() {
        assertEquals(r270, rememberLandscape(lastLandscape = r90, seen = r270))
        assertEquals(r90, rememberLandscape(lastLandscape = null, seen = r90))
        assertEquals(r270, rememberLandscape(lastLandscape = r270, seen = r0))
        assertNull(rememberLandscape(lastLandscape = null, seen = r180))
    }
}
