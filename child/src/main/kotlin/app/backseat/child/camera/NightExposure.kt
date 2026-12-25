package app.backseat.child.camera

import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** No frame is exposed for longer: about two pictures a second, well inside the remote's 3 s of patience. */
const val MAX_NIGHT_EXPOSURE_NS = 400_000_000L

/** What night can set by hand: exposure time and sensitivity. */
data class NightLimits(val timeNs: LongRange, val iso: IntRange)

data class NightExposure(val timeNs: Long, val iso: Int)

/** How a camera is made to see more in the dark. */
sealed interface NightMode {
    /** Exposure by hand, steered by a [NightMeter]. */
    data class Manual(val limits: NightLimits) : NightMode

    /** The camera's own exposure at its slowest frame rate, which leaves it the most time per frame. */
    data class SlowAuto(val fps: IntRange) : NightMode
}

/**
 * The best a camera with these characteristics can do, or null when it has nothing beyond its usual
 * picture. By hand only if that allows clearly more than the usual 1/15 s or so per frame.
 */
fun nightMode(manualSensor: Boolean, exposureNs: LongRange?, iso: IntRange?, fps: List<IntRange>): NightMode? {
    if (manualSensor && exposureNs != null && iso != null && exposureNs.last >= WORTHWHILE_NS) {
        return NightMode.Manual(NightLimits(exposureNs.first..minOf(exposureNs.last, MAX_NIGHT_EXPOSURE_NS), iso))
    }
    val slowest = fps.minWithOrNull(compareBy({ it.first }, { it.last })) ?: return null
    return if (slowest.first < USUAL_FPS) NightMode.SlowAuto(slowest) else null
}

/**
 * Steers a manual exposure by the brightness of the frames it gives. A child asleep hardly moves, so
 * a longer time comes before more gain, which only adds noise.
 *
 * One thread only: the one the frames arrive on.
 */
class NightMeter(private val limits: NightLimits) {

    /** What the camera should use now. */
    var exposure = split(START_NS.toDouble() * START_ISO)
        private set
    private var settling = SETTLE_FRAMES

    /**
     * A frame of brightness [mean] (0..255) arrived; returns the new [exposure] if it should change.
     * The first frames after a change were still exposed the old way, and are not judged.
     */
    fun onFrame(mean: Int): NightExposure? {
        if (settling > 0) {
            settling--
            return null
        }
        if (mean in GOOD) return null
        // Brightness is gamma-coded; exposure is linear in light.
        val factor = (TARGET.toDouble() / maxOf(mean, 1)).pow(GAMMA).coerceIn(1 / MAX_STEP, MAX_STEP)
        val next = split(exposure.timeNs.toDouble() * exposure.iso * factor)
        if (next == exposure) return null // at a limit
        exposure = next
        settling = SETTLE_FRAMES
        return next
    }

    /** Divides [total] (time times sensitivity): all the time there is first, then sensitivity. */
    private fun split(total: Double): NightExposure {
        val time = (total / limits.iso.first).roundToLong().coerceIn(limits.timeNs)
        return NightExposure(time, (total / time).roundToInt().coerceIn(limits.iso))
    }

    private companion object {
        const val START_NS = 100_000_000L
        const val START_ISO = 800
        const val SETTLE_FRAMES = 3
        const val TARGET = 110
        val GOOD = 85..140
        const val GAMMA = 2.2
        const val MAX_STEP = 4.0
    }
}

/** The mean brightness, 0..255, of an RGBA picture, from every eighth pixel of every eighth row. */
fun meanLuma(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int): Int {
    var sum = 0L
    var count = 0
    for (y in 0 until height step SAMPLE) {
        for (x in 0 until width step SAMPLE) {
            val at = y * rowStride + x * 4
            val r = rgba.get(at).toInt() and 0xFF
            val g = rgba.get(at + 1).toInt() and 0xFF
            val b = rgba.get(at + 2).toInt() and 0xFF
            sum += (299 * r + 587 * g + 114 * b) / 1000
            count++
        }
    }
    return if (count == 0) 0 else (sum / count).toInt()
}

private const val SAMPLE = 8

private const val WORTHWHILE_NS = 100_000_000L

/** The slowest rate a camera's usual automatic exposure is taken to go down to. */
private const val USUAL_FPS = 15
