package app.backseat.child.lock

/** How long one finger must stay in a corner area to open the PIN pad. */
const val CORNER_HOLD_MS = 3_000L

/** The four areas at the screen's corners where a parent holds a finger to reach the PIN pad. */
object Corners {
    /**
     * True when ([x], [y]) is in one of the four corner areas of a [width] x [height] screen. Each area
     * is [cornerPx] tall and [cornerWidthPx] wide (by default square), measured from the screen's edges.
     */
    fun isCorner(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        cornerPx: Float,
        cornerWidthPx: Float = cornerPx,
    ): Boolean {
        val atSide = x < cornerWidthPx || x > width - cornerWidthPx
        val atTopOrBottom = y < cornerPx || y > height - cornerPx
        return atSide && atTopOrBottom
    }
}

/** A finger's position on the screen, in pixels. */
data class Point(val x: Float, val y: Float)

/**
 * Follows the fingers on the screen and tells when one finger has stayed in a corner area for
 * [CORNER_HOLD_MS]. Lifting it or moving it out of the area starts the hold again; more than one finger
 * (a child's whole hand) cancels it, and nothing counts again until every finger is lifted.
 */
class CornerHold(private val inCorner: (x: Float, y: Float) -> Boolean) {
    /** When the current hold began; null when there is none. */
    private var startedAt: Long? = null

    /** Set by several fingers (or [reset]); cleared when every finger is up. */
    private var spoiled = false

    /** Call with the fingers now down after every touch event; [now] in ms on a monotonic clock. */
    fun onPointers(pressed: List<Point>, now: Long) {
        when {
            pressed.isEmpty() -> {
                spoiled = false
                startedAt = null
            }
            pressed.size > 1 -> {
                spoiled = true
                startedAt = null
            }
            spoiled -> startedAt = null
            inCorner(pressed[0].x, pressed[0].y) -> if (startedAt == null) startedAt = now
            else -> startedAt = null
        }
    }

    /** How long the current hold still has to go (at least 0); null when no hold is under way. */
    fun remainingMs(now: Long): Long? = startedAt?.let { (it + CORNER_HOLD_MS - now).coerceAtLeast(0) }

    fun isDue(now: Long): Boolean = remainingMs(now) == 0L

    /** Ends the current hold; the finger still down does not start a new one until it is lifted. */
    fun reset() {
        startedAt = null
        spoiled = true
    }
}
