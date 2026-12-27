package app.backseat.child.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.backseat.child.R
import app.backseat.child.lock.CornerHold
import app.backseat.child.lock.Corners
import app.backseat.child.lock.PinAttempts
import app.backseat.child.lock.Point
import kotlinx.coroutines.delay

/**
 * Covers the screen while locked: every touch ends here, and only shows a lock icon for a moment
 * (unless not [showsTouches]: under Sleep, a touch shows nothing at all).
 * One finger held in a corner area for `CORNER_HOLD_MS` opens [PinDialog]; a right PIN goes to
 * [unlockWithPin], which unlocks, and this overlay goes away with the lock. [attempts] is shared with
 * the parent-settings entry, so the cool-down holds across both.
 *
 * The corner areas are [CORNER_SIZE] tall and reach [CORNER_SIZE] past the side inset, so they can be
 * reached when a zip tie lies over the physical corner.
 */
@Composable
fun LockOverlay(attempts: PinAttempts, unlockWithPin: suspend (String) -> Boolean, showsTouches: Boolean = true, onTouch: () -> Unit = {}) {
    val currentOnTouch by rememberUpdatedState(onTouch)
    var padOpen by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    var iconShown by remember { mutableStateOf(false) }

    LaunchedEffect(touches) {
        if (touches == 0) return@LaunchedEffect
        iconShown = true
        delay(LOCK_ICON_MS)
        iconShown = false
    }
    // Back does nothing while locked; the pad, when open, closes on Back instead.
    BackHandler {}

    val sideInset = LocalSideInset.current
    val cornerPx = with(LocalDensity.current) { CORNER_SIZE.toPx() }
    val cornerWidthPx = with(LocalDensity.current) { (sideInset + CORNER_SIZE).toPx() }

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(cornerPx, cornerWidthPx) {
                    val hold = CornerHold { x, y ->
                        Corners.isCorner(x, y, size.width.toFloat(), size.height.toFloat(), cornerPx, cornerWidthPx)
                    }
                    awaitPointerEventScope {
                        while (true) {
                            val remaining = hold.remainingMs(SystemClock.uptimeMillis())
                            val event = if (remaining == null) {
                                awaitPointerEvent(PointerEventPass.Initial)
                            } else {
                                withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Initial) }
                            }
                            if (event == null) { // the finger stayed for the whole hold
                                if (hold.isDue(SystemClock.uptimeMillis())) {
                                    hold.reset()
                                    if (attempts.canOpen()) padOpen = true
                                }
                                continue
                            }
                            if (event.changes.any { it.changedToDown() }) {
                                if (showsTouches) touches++
                                currentOnTouch()
                            }
                            val pressed = event.changes.filter { it.pressed }.map { Point(it.position.x, it.position.y) }
                            event.changes.forEach { it.consume() }
                            hold.onPointers(pressed, SystemClock.uptimeMillis())
                        }
                    }
                },
        )
        AnimatedVisibility(
            visible = iconShown && !padOpen,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center).padding(horizontal = sideInset),
        ) {
            Box(
                Modifier.size(104.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_lock),
                    stringResource(R.string.locked),
                    tint = Color.White,
                    modifier = Modifier.size(56.dp),
                )
            }
        }
        if (padOpen) {
            PinDialog(attempts, unlockWithPin, onClose = { padOpen = false })
        }
    }
}

/** Height of a corner area, and how far it reaches past the side inset. Also used by [ParentEntry]. */
internal val CORNER_SIZE = 96.dp

private const val LOCK_ICON_MS = 1_500L
