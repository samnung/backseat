package app.backseat.child.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameTimeTest {
    @Test fun aTenthOfTheWayIn() = assertEquals(2_300L, thumbnailFrameAtMs(23_000))

    @Test fun atMostTenSeconds() = assertEquals(10_000L, thumbnailFrameAtMs(479_960))

    @Test fun oneSecondWhenTheDurationIsUnknown() {
        assertEquals(1_000L, thumbnailFrameAtMs(0))
        assertEquals(1_000L, thumbnailFrameAtMs(-1))
    }
}
