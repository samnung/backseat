package app.backseat.child.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Space kept clear at the left and right ends of the screen, on top of the system insets: the
 * car mount's zip ties cross the display there. Everything a person must see or touch stays inside it.
 */
val DefaultSideInset: Dp = SideMargin.DEFAULT_DP.dp

/**
 * The side inset in effect. Screens read it from here; it is provided at the root, from the parent's
 * `Side margin` setting.
 */
val LocalSideInset = staticCompositionLocalOf { DefaultSideInset }

/** The `Side margin` setting: the side inset in dp, changed with minus and plus in [STEPS_DP]. */
object SideMargin {
    val STEPS_DP = listOf(0, 24, 48, 72, 96, 120, 144)
    const val DEFAULT_DP = 96

    /** The next step above [dp], or the largest. */
    fun larger(dp: Int): Int = STEPS_DP.firstOrNull { it > dp } ?: STEPS_DP.last()

    /** The next step below [dp], or the smallest. */
    fun smaller(dp: Int): Int = STEPS_DP.lastOrNull { it < dp } ?: STEPS_DP.first()

    /** A stored value, kept between the smallest and the largest step. */
    fun inRange(dp: Int): Int = dp.coerceIn(STEPS_DP.first(), STEPS_DP.last())
}
