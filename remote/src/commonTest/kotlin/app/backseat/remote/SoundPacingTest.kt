package app.backseat.remote

import app.backseat.protocol.SoundFormat
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class SoundPacingTest {

    @Test fun aCushionIsLaidOnlyWhenNothingIsWaiting() {
        assertEquals(Pace.AfterCushion, paceFor(waitingMs = 0))
        assertEquals(Pace.Play, paceFor(waitingMs = 1))
        assertEquals(Pace.Play, paceFor(waitingMs = 200))
    }

    @Test fun soundThatPiledUpIsSkippedSoItNeverRunsLate() {
        assertEquals(Pace.Play, paceFor(waitingMs = 999))
        assertEquals(Pace.Skip, paceFor(waitingMs = 1_000))
        assertEquals(Pace.Skip, paceFor(waitingMs = 5_000))
    }

    @Test fun theBeepIsHeardAndStartsAndEndsQuietly() {
        val beep = beepSamples()
        assertTrue(beep.size in SoundFormat.SAMPLE_RATE / 4..SoundFormat.SAMPLE_RATE, "${beep.size}")
        assertTrue(beep.maxOf { abs(it.toInt()) } > Short.MAX_VALUE / 3)
        assertTrue(abs(beep.first().toInt()) < 100 && abs(beep.last().toInt()) < 100)
    }

    @Test fun samplesAreLittleEndian() {
        assertEquals(listOf<Short>(1, -2, 256), samplesOf(byteArrayOf(1, 0, -2, -1, 0, 1)).toList())
        assertEquals(listOf<Short>(1), samplesOf(byteArrayOf(1, 0, 9)).toList()) // half a sample is nothing
    }

    @Test fun theSpeakerPlaysOnlyWhileItMovesOn() {
        val time = TestTimeSource()
        val playing = Progress(time)
        assertFalse(playing.recent) // nothing has been played yet
        playing.moved()
        time += 1_900.milliseconds
        assertTrue(playing.recent)
        time += 200.milliseconds
        assertFalse(playing.recent)
    }
}
