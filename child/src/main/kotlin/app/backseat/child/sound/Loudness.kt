package app.backseat.child.sound

import kotlin.math.abs
import kotlin.math.min

/**
 * Makes one recording's quiet sounds louder and leaves the loud ones bearable. A phone's microphone
 * records a sleeping child at about a thousandth of full scale, which another phone plays too quietly to
 * hear; a cry next to it nearly fills the scale already.
 *
 * What is quiet is raised by up to [MOST]; a louder sound brings that down at once, so that it peaks at
 * [LOUDEST], and afterwards it returns within a second or two. Give it the pieces in order.
 */
class Loudness {
    private var gain = MOST

    fun even(chunk: ByteArray): ByteArray {
        val samples = IntArray(chunk.size / 2) { (chunk[it * 2 + 1].toInt() shl 8) or (chunk[it * 2].toInt() and 0xFF) }
        val peak = samples.maxOfOrNull { abs(it) } ?: return chunk
        val wanted = if (peak == 0) MOST else min(MOST, LOUDEST / peak)
        val before = gain
        gain = min(wanted, before * RISE)
        // Down within a few milliseconds, up over the whole piece: a gain that jumped would crackle.
        val ramp = if (gain < before) min(DOWN_SAMPLES, samples.size) else samples.size
        val louder = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val now = before + (gain - before) * min(1f, (i + 1f) / ramp)
            val sample = (samples[i] * now).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            louder[i * 2] = sample.toByte()
            louder[i * 2 + 1] = (sample shr 8).toByte()
        }
        return louder
    }

    private companion object {
        /** 30 dB. */
        const val MOST = 32f
        const val LOUDEST = 0.7f * Short.MAX_VALUE

        /** Per piece of 40 ms: about 20 dB a second. */
        const val RISE = 1.1f

        /** 5 ms. */
        const val DOWN_SAMPLES = 80
    }
}
