package app.backseat.child.camera

import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameFitTest {

    /** A compressor whose result at each quality has the size given; records the qualities asked for. */
    private class Sizes(private val bytesAt: Map<Int, Int>) {
        val asked = mutableListOf<Int>()
        fun compress(quality: Int): ByteArray {
            asked += quality
            return ByteArray(bytesAt.getValue(quality))
        }
    }

    private val limit = CAMERA_MAX_FRAME_BYTES

    @Test fun aFrameThatFitsIsCompressedOnce() {
        val sizes = Sizes(mapOf(60 to 30_000))
        val fitted = fitFrame(compress = sizes::compress)
        assertEquals(60, fitted.quality)
        assertEquals(30_000, fitted.bytes.size)
        assertEquals(listOf(60), sizes.asked)
    }

    @Test fun exactlyTheLimitFits() {
        val sizes = Sizes(mapOf(60 to limit))
        assertEquals(60, fitFrame(compress = sizes::compress).quality)
        assertEquals(listOf(60), sizes.asked)
    }

    @Test fun overTheLimitTriesQuality40() {
        val sizes = Sizes(mapOf(60 to limit + 1, 40 to 50_000))
        val fitted = fitFrame(compress = sizes::compress)
        assertEquals(40, fitted.quality)
        assertEquals(50_000, fitted.bytes.size)
        assertEquals(listOf(60, 40), sizes.asked)
    }

    @Test fun thenQuality25() {
        val sizes = Sizes(mapOf(60 to 90_000, 40 to 70_000, 25 to 60_000))
        val fitted = fitFrame(compress = sizes::compress)
        assertEquals(25, fitted.quality)
        assertEquals(60_000, fitted.bytes.size)
        assertEquals(listOf(60, 40, 25), sizes.asked)
    }

    @Test fun whenNothingFitsTheLastTryIsReturnedForTheServerToDrop() {
        val sizes = Sizes(mapOf(60 to 120_000, 40 to 100_000, 25 to 80_000))
        val fitted = fitFrame(compress = sizes::compress)
        assertEquals(25, fitted.quality)
        assertEquals(80_000, fitted.bytes.size)
        assertEquals(listOf(60, 40, 25), sizes.asked)
    }

    @Test fun theNormalQualityIsTheFirst() {
        assertEquals(listOf(60, 40, 25), FRAME_QUALITIES)
    }
}
