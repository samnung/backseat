package app.backseat.child.ui

import app.backseat.protocol.BRIGHTNESS_MAX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepLightTest {
    @Test fun theFirstStepIsTheDimmestTheScreenGoes() {
        assertEquals(0.01f, sleepLightWindow(1), 0.0001f)
        assertEquals(0.01f, sleepLightWindow(0), 0.0001f) // black anyway
    }

    @Test fun theLastStepIsFullAndEachIsBrighter() {
        assertEquals(1f, sleepLightWindow(BRIGHTNESS_MAX), 0.001f)
        for (level in 2..BRIGHTNESS_MAX) assertTrue(sleepLightWindow(level) > sleepLightWindow(level - 1))
        assertTrue(sleepLightWindow(3) < 0.05f) // the low steps stay close together
    }
}
