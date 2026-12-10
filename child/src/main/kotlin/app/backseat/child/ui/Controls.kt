package app.backseat.child.ui

import java.util.Locale

/** `m:ss`, or `h:mm:ss` from one hour; negative times show as `0:00`. */
fun formatTime(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0) / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(Locale.ROOT, hours, minutes, seconds)
    } else {
        "%d:%02d".format(Locale.ROOT, minutes, seconds)
    }
}

/**
 * Turns a slider drag into step commands. The controller applies steps later than the slider moves,
 * so each step is counted from the level last asked for, not from the level the state shows yet:
 * the steps of one drag add up to exactly the distance dragged.
 */
class LevelDrag(start: Int) {
    /** The level the steps sent so far lead to. */
    var target: Int = start
        private set

    /** The step that takes the level from [target] to [level]; 0 when it is already there. */
    fun stepTo(level: Int): Int {
        val step = level - target
        target = level
        return step
    }
}
