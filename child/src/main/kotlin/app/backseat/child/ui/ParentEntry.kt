package app.backseat.child.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import app.backseat.child.lock.CornerHold
import app.backseat.child.lock.Corners
import app.backseat.child.lock.PinAttempts
import app.backseat.child.lock.Point

/**
 * Around the library and the player while unlocked: the same corner hold as [LockOverlay], then the
 * PIN, opens parent settings ([onOpen]). The touches are only watched, never taken or delayed, so the
 * child's taps and scrolls work as before; only once the hold opens the pad is the rest of that
 * gesture taken, so lifting the finger does not also press the tile or control under it.
 */
@Composable
fun ParentEntry(
    enabled: Boolean,
    attempts: PinAttempts,
    checkPin: suspend (String) -> Boolean,
    onOpen: () -> Unit,
    /** Receives whether this entry's PIN pad is open over it (then Back is the pad's). */
    content: @Composable (entryPadOpen: Boolean) -> Unit,
) {
    var padOpen by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) padOpen = false
    }

    val sideInset = LocalSideInset.current
    val cornerPx = with(LocalDensity.current) { CORNER_SIZE.toPx() }
    val cornerWidthPx = with(LocalDensity.current) { (sideInset + CORNER_SIZE).toPx() }

    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(enabled, cornerPx, cornerWidthPx) {
                if (!enabled) return@pointerInput
                val hold = CornerHold { x, y ->
                    Corners.isCorner(x, y, size.width.toFloat(), size.height.toFloat(), cornerPx, cornerWidthPx)
                }
                // True from the moment the pad opens until every finger of that gesture is up.
                var swallowing = false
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
                                if (attempts.canOpen()) {
                                    padOpen = true
                                    swallowing = true
                                }
                            }
                            continue
                        }
                        val pressed = event.changes.filter { it.pressed }.map { Point(it.position.x, it.position.y) }
                        if (swallowing) {
                            event.changes.forEach { it.consume() }
                            if (pressed.isEmpty()) swallowing = false
                        }
                        // While the pad is open, touches on it are not holds.
                        hold.onPointers(if (padOpen) emptyList() else pressed, SystemClock.uptimeMillis())
                    }
                }
            },
    ) {
        content(padOpen)
        if (padOpen) {
            PinStep(
                attempts = attempts,
                check = checkPin,
                onAccepted = {
                    padOpen = false
                    onOpen()
                },
                onCancel = { padOpen = false },
            )
        }
    }
}
