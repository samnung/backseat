package app.backseat.child.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.backseat.child.lock.PinAttempts
import app.backseat.protocol.BRIGHTNESS_MAX
import kotlin.math.pow

/**
 * Over everything while sleeping, the lock included: opaque black, and nothing a touch can light up.
 * While [lit] it is one warm white instead, so the camera sees the child; it fades in and out, as a
 * sudden light could wake them. How bright is the window's brightness ([sleepLightWindow]).
 * It is the lock without its lock icon: the corner hold still opens the PIN pad (the only thing that
 * shows here), and the right PIN goes to [unlockWithPin], which ends Sleep and unlocks.
 */
@Composable
fun SleepOverlay(lit: Boolean, attempts: PinAttempts, unlockWithPin: suspend (String) -> Boolean) {
    val color by animateColorAsState(if (lit) WARM_WHITE else Color.Black, tween(FADE_MS), label = "sleepLight")
    Box(Modifier.fillMaxSize().background(color)) {
        LockOverlay(attempts, unlockWithPin, showsTouches = false)
    }
}

/**
 * The window brightness for a light [level] of 1..[BRIGHTNESS_MAX]: from the dimmest the screen goes to
 * full, each step brighter by the same factor, so the low steps used next to a sleeping child are fine.
 */
fun sleepLightWindow(level: Int): Float {
    val step = (level.coerceIn(1, BRIGHTNESS_MAX) - 1).toFloat() / (BRIGHTNESS_MAX - 1)
    return DIMMEST_WINDOW * (1 / DIMMEST_WINDOW).pow(step)
}

/** The lowest window brightness used: 0 would leave the choice to the system on some phones. */
const val DIMMEST_WINDOW = 0.01f

private val WARM_WHITE = Color(0xFFFFE2BD)
private const val FADE_MS = 1_000
