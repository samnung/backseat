package app.backseat.child.sound

import app.backseat.protocol.SoundFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Quiet sounds made louder, loud ones kept bearable. */
class LoudnessTest {
    private val loudness = Loudness()

    private fun chunk(sample: (Int) -> Int): ByteArray {
        val bytes = ByteArray(SoundFormat.CHUNK_BYTES)
        for (i in 0 until bytes.size / 2) {
            val value = sample(i)
            bytes[i * 2] = value.toByte()
            bytes[i * 2 + 1] = (value shr 8).toByte()
        }
        return bytes
    }

    /** 400 Hz: whole waves in a chunk, so chunks join without a step. */
    private fun tone(peak: Int) = chunk { (peak * sin(2 * PI * 400 * it / SoundFormat.SAMPLE_RATE)).toInt() }

    private fun samples(chunk: ByteArray) = List(chunk.size / 2) { ((chunk[it * 2 + 1].toInt() shl 8) or (chunk[it * 2].toInt() and 0xFF)).toShort().toInt() }

    private fun peak(chunk: ByteArray) = samples(chunk).maxOf { abs(it) }

    @Test fun aSleepingChildsBreathIsMadeAboutThirtyTimesLouder() {
        val heard = List(5) { peak(loudness.even(tone(100))) }
        heard.forEach { assertTrue("$heard", it in 3_000..3_300) }
    }

    @Test fun aCryIsNotMadeLouder() {
        loudness.even(tone(100))
        loudness.even(tone(30_000)) // the start of it
        val heard = peak(loudness.even(tone(30_000)))
        assertTrue("$heard", heard in 18_000..24_000)
    }

    @Test fun aSuddenNoiseNeverWrapsAround() {
        loudness.even(tone(100))
        val bang = chunk { Short.MAX_VALUE.toInt() }
        assertTrue(samples(loudness.even(bang)).all { it > 0 })
        val other = Loudness().also { it.even(tone(100)) }
        assertTrue(samples(other.even(chunk { Short.MIN_VALUE.toInt() })).all { it < 0 })
    }

    @Test fun afterALoudNoiseQuietSoundsComeBackGraduallyWithinTwoSeconds() {
        repeat(5) { loudness.even(tone(30_000)) }
        val heard = List(50) { peak(loudness.even(tone(100))) }
        assertTrue("${heard.first()}", heard.first() < 200)
        assertEquals(heard.sorted(), heard)
        assertTrue("${heard.last()}", heard.last() in 3_000..3_300)
    }

    /** A gain that jumped between two pieces would crackle. */
    @Test fun gettingLouderDoesNotCrackle() {
        repeat(5) { loudness.even(tone(30_000)) }
        val all = List(50) { samples(loudness.even(chunk { 100 })) }.flatten()
        assertTrue(all.zipWithNext { a, b -> abs(b - a) }.max() <= 5)
    }

    @Test fun silenceStaysSilence() {
        assertTrue(samples(loudness.even(chunk { 0 })).all { it == 0 })
    }
}
