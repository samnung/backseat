package app.backseat.child.camera

import java.nio.ByteBuffer
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NightExposureTest {

    private val ms = 1_000_000L
    private val limits = NightLimits(timeNs = 100_000L..400 * ms, iso = 100..3200)

    // --- What a camera can do ---

    @Test fun aManualCameraIsDrivenByHandUpToTheCap() {
        val mode = nightMode(manualSensor = true, exposureNs = 50_000L..30_000 * ms, iso = 50..6400, fps = listOf(15..30, 7..30))
        assertEquals(NightMode.Manual(NightLimits(50_000L..MAX_NIGHT_EXPOSURE_NS, 50..6400)), mode)
    }

    @Test fun aManualCameraWithShortExposuresUsesItsSlowestAutomaticRate() {
        val mode = nightMode(manualSensor = true, exposureNs = 50_000L..33 * ms, iso = 50..6400, fps = listOf(30..30, 7..30, 7..15))
        assertEquals(NightMode.SlowAuto(7..15), mode)
    }

    @Test fun withoutManualControlTheSlowestAutomaticRateIsUsed() {
        assertEquals(NightMode.SlowAuto(8..30), nightMode(false, null, null, listOf(15..30, 8..30, 30..30)))
    }

    @Test fun aCameraThatCanDoNeitherHasNoNight() {
        assertNull(nightMode(false, null, null, listOf(15..30, 30..30)))
        assertNull(nightMode(false, null, null, emptyList()))
        assertNull(nightMode(true, null, null, emptyList()))
    }

    // --- The meter ---

    /** Runs the meter against a scene until it has settled; returns the last mean. */
    private fun settle(meter: NightMeter, scene: Double, frames: Int = 60): Int {
        var mean = 0
        repeat(frames) {
            val light = scene * (meter.exposure.timeNs / 1e9) * meter.exposure.iso
            mean = (255 * light.pow(1 / 2.2)).toInt().coerceIn(0, 255)
            meter.onFrame(mean)
        }
        return mean
    }

    @Test fun settlesNearTheTargetInDarkAndInBrightScenes() {
        // From near darkness that still fits the limits to daylight.
        for (scene in listOf(0.0005, 0.002, 0.05, 1.0, 10.0)) {
            val mean = settle(NightMeter(limits), scene)
            assertTrue("scene $scene gives $mean", mean in 80..145)
        }
    }

    @Test fun totalDarknessEndsAtTheLimitsAndStaysThere() {
        val meter = NightMeter(limits)
        settle(meter, 0.0)
        assertEquals(NightExposure(400 * ms, 3200), meter.exposure)
        repeat(20) { assertNull(meter.onFrame(0)) }
    }

    @Test fun lightTurnedOffIsFollowed() {
        val meter = NightMeter(limits)
        settle(meter, 1.0)
        assertTrue(settle(meter, 0.002) in 80..145)
    }

    @Test fun aLongerTimeComesBeforeMoreGain() {
        val meter = NightMeter(limits)
        settle(meter, 0.002)
        assertEquals(400 * ms, meter.exposure.timeNs)
        assertTrue(meter.exposure.iso < 3200)
    }

    @Test fun waitsForAChangeToReachThePictureBeforeTheNext() {
        val meter = NightMeter(limits)
        while (meter.onFrame(10) == null) Unit
        repeat(3) { assertNull(meter.onFrame(10)) }
        assertNotNull(meter.onFrame(10))
    }

    // --- The mean ---

    @Test fun meanOfAPictureIgnoresTheRowPadding() {
        val width = 32
        val height = 16
        val stride = width * 4 + 64
        val buffer = ByteBuffer.allocate(stride * height)
        for (y in 0 until height) for (x in 0 until stride) buffer.put(if (x < width * 4) 100 else -1)
        assertEquals(100, meanLuma(buffer, width, height, stride))
    }

    @Test fun meanWeighsGreenMost() {
        fun mean(r: Int, g: Int, b: Int): Int {
            val buffer = ByteBuffer.allocate(16 * 16 * 4)
            repeat(256) { buffer.put(r.toByte()).put(g.toByte()).put(b.toByte()).put(-1) }
            return meanLuma(buffer, 16, 16, 64)
        }
        assertTrue(mean(0, 200, 0) > mean(200, 0, 0))
        assertTrue(mean(200, 0, 0) > mean(0, 0, 200))
        assertEquals(255, mean(255, 255, 255))
    }
}
