package app.backseat.child.ui

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.backseat.child.R
import app.backseat.child.lock.PinAttempts
import app.backseat.child.setup.NewPinEntry

/**
 * One [PinDialog] that asks [check]: [onAccepted] once it says yes and the pad has closed, [onCancel]
 * when the pad closes any other way (Cancel, Back, idle, too many wrong PINs).
 */
@Composable
fun PinStep(
    attempts: PinAttempts,
    check: suspend (String) -> Boolean,
    onAccepted: () -> Unit,
    onCancel: () -> Unit,
    title: String? = null,
    message: String? = null,
) {
    val accepted = remember { booleanArrayOf(false) }
    PinDialog(
        attempts = attempts,
        unlockWithPin = { pin -> check(pin).also { if (it) accepted[0] = true } },
        onClose = { if (accepted[0]) onAccepted() else onCancel() },
        title = title,
        message = message,
    )
}

/**
 * Types a new PIN twice ([NewPinEntry]) and saves it with [setPin]. A PIN that would be refused shakes
 * and is typed again under `Use different digits`; a repeat that differs shakes and starts again.
 */
@Composable
fun NewPinPads(setPin: suspend (String) -> Boolean, onDone: () -> Unit, onCancel: () -> Unit) {
    val entry = remember { NewPinEntry() }
    // Its own count: refusals here are not wrong PINs, and must not start the unlock cool-down.
    val attempts = remember { PinAttempts(clock = SystemClock::elapsedRealtime) }
    var step by remember { mutableStateOf(entry.step) }
    var note by remember { mutableStateOf<Int?>(null) }
    // A fresh pad for each accepted step, so the dots start empty.
    var pad by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf(false) }

    key(pad) {
        PinStep(
            attempts = attempts,
            check = { pin ->
                val outcome = entry.entered(pin)
                step = entry.step
                when (outcome) {
                    NewPinEntry.Outcome.Refused -> {
                        note = R.string.pin_use_different
                        false
                    }
                    NewPinEntry.Outcome.Mismatch -> {
                        note = R.string.pin_mismatch
                        false
                    }
                    NewPinEntry.Outcome.Repeat -> {
                        note = null
                        true
                    }
                    is NewPinEntry.Outcome.Done -> setPin(outcome.pin).also {
                        saved = it
                        if (!it) note = R.string.pin_use_different
                    }
                }
            },
            onAccepted = { if (saved) onDone() else pad++ },
            onCancel = onCancel,
            title = stringResource(if (step == NewPinEntry.Step.Enter) R.string.pin_new else R.string.pin_repeat),
            message = note?.let { stringResource(it) },
        )
    }
}
