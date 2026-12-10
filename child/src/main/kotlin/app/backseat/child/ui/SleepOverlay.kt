package app.backseat.child.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.backseat.child.lock.PinAttempts

/**
 * Over everything while sleeping, the lock included: opaque black, and nothing a touch can light up.
 * It is the lock without its lock icon: the corner hold still opens the PIN pad (the only thing that
 * shows here), and the right PIN goes to [unlockWithPin], which ends Sleep and unlocks.
 */
@Composable
fun SleepOverlay(attempts: PinAttempts, unlockWithPin: suspend (String) -> Boolean) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        LockOverlay(attempts, unlockWithPin, showsTouches = false)
    }
}
