package app.backseat.remote

import app.backseat.protocol.SoundFormat
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** What to do with a piece of sound that has just arrived. */
internal enum class Pace {
    Play,

    /** After [CUSHION_MS] of silence, so the next pieces may arrive unevenly without a gap. */
    AfterCushion,

    /** Too much is waiting already: it came in a burst after a pause, and would be heard late from now on. */
    Skip,
}

internal const val CUSHION_MS = 160
internal const val MOST_WAITING_MS = 1_000

/** [waitingMs]: the sound handed to the speaker and not played yet. */
internal fun paceFor(waitingMs: Int): Pace = when {
    waitingMs <= 0 -> Pace.AfterCushion
    waitingMs >= MOST_WAITING_MS -> Pace.Skip
    else -> Pace.Play
}

/** Whether a speaker really plays: it does while what was handed to it keeps getting played. */
internal class Progress(private val time: TimeSource = TimeSource.Monotonic) {
    private var movedAt: TimeMark? = null

    /** False until something was played, and from two seconds after the last of it. */
    val recent: Boolean get() = movedAt?.let { it.elapsedNow() < 2.seconds } == true

    fun moved() {
        movedAt = time.markNow()
    }
}

/** The 16-bit little-endian samples in [chunk]. */
internal fun samplesOf(chunk: ByteArray): ShortArray =
    ShortArray(chunk.size / 2) { ((chunk[it * 2 + 1].toInt() shl 8) or (chunk[it * 2].toInt() and 0xFF)).toShort() }

/** Two short tones with a pause between them, each fading in and out so it does not click. */
internal fun beepSamples(): ShortArray {
    val tone = SoundFormat.SAMPLE_RATE * TONE_MS / 1_000
    val pause = SoundFormat.SAMPLE_RATE * PAUSE_MS / 1_000
    val fade = SoundFormat.SAMPLE_RATE * FADE_MS / 1_000
    return ShortArray(tone * 2 + pause) { i ->
        val at = if (i < tone) i else i - tone - pause
        if (at !in 0 until tone) return@ShortArray 0
        val level = min(1f, min(at, tone - 1 - at) / fade.toFloat())
        (sin(2 * PI * BEEP_HZ * at / SoundFormat.SAMPLE_RATE) * level * BEEP_LEVEL * Short.MAX_VALUE).toInt().toShort()
    }
}

private const val BEEP_HZ = 1_000
private const val BEEP_LEVEL = 0.6
private const val TONE_MS = 150
private const val PAUSE_MS = 100
private const val FADE_MS = 10
