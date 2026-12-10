package app.backseat.child.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.backseat.child.R
import app.backseat.child.lock.PinAttempts
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The PIN pad: a full-screen layer in the activity's own window (so the window keeps focus). Four
 * dots, never the digits; the fourth digit submits. A wrong PIN shakes the dots and clears them;
 * after too many in a row ([attempts]) the pad closes. It also closes on Cancel, on Back and after
 * [PIN_IDLE_CLOSE_MS] without a key press. [title], when given, is shown above the dots and
 * [message] under them (the parent screens use the pad to type a new PIN too).
 */
@Composable
fun PinDialog(
    attempts: PinAttempts,
    unlockWithPin: suspend (String) -> Boolean,
    onClose: () -> Unit,
    title: String? = null,
    message: String? = null,
) {
    var entered by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var presses by remember { mutableIntStateOf(0) }
    val shake = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    BackHandler(onBack = onClose)
    LaunchedEffect(presses) {
        delay(PIN_IDLE_CLOSE_MS)
        onClose()
    }

    fun submit(pin: String) {
        checking = true
        scope.launch {
            if (unlockWithPin(pin)) {
                // The lock is released, and this pad goes away with the overlay.
                attempts.right()
                onClose()
                return@launch
            }
            val mustClose = attempts.wrong()
            shake.animateTo(0f, keyframes {
                durationMillis = SHAKE_MS
                -24f at 50
                24f at 150
                -16f at 250
                8f at 330
            })
            entered = ""
            checking = false
            if (mustClose) onClose()
        }
    }

    fun press(key: Key) {
        if (checking) return
        presses++
        when (key) {
            is Key.Digit -> {
                entered += key.digit
                if (entered.length == PIN_DIGITS) submit(entered)
            }
            Key.Backspace -> entered = entered.dropLast(1)
            Key.Cancel -> onClose()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.9f))
            // Takes every touch that misses a key, so none reaches the lock overlay underneath.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(horizontal = LocalSideInset.current, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(64.dp), verticalAlignment = Alignment.CenterVertically) {
            // A fixed width, so the keys do not move when the text under the dots changes.
            Column(
                Modifier.width(TEXT_WIDTH),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                title?.let { Text(it, color = Color.White, fontSize = 22.sp, textAlign = TextAlign.Center) }
                Dots(entered.length, Modifier.offset { IntOffset(shake.value.dp.roundToPx(), 0) })
                message?.let { Text(it, color = Color.White.copy(alpha = 0.8f), fontSize = 17.sp, textAlign = TextAlign.Center) }
            }
            Keypad(::press)
        }
    }
}

@Composable
private fun Dots(filled: Int, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        repeat(PIN_DIGITS) { i ->
            val dot = Modifier.size(22.dp).clip(CircleShape)
            Box(if (i < filled) dot.background(Color.White) else dot.border(2.dp, Color.White, CircleShape))
        }
    }
}

private sealed interface Key {
    data class Digit(val digit: Char) : Key
    data object Backspace : Key
    data object Cancel : Key
}

private val KEY_ROWS: List<List<Key>> = listOf(
    "123".map(Key::Digit),
    "456".map(Key::Digit),
    "789".map(Key::Digit),
    listOf(Key.Cancel, Key.Digit('0'), Key.Backspace),
)

@Composable
private fun Keypad(onKey: (Key) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        KEY_ROWS.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { key -> KeyButton(key) { onKey(key) } }
            }
        }
    }
}

@Composable
private fun KeyButton(key: Key, onClick: () -> Unit) {
    Box(
        Modifier
            .size(KEY_SIZE)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.15f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when (key) {
            is Key.Digit -> Text(key.digit.toString(), color = Color.White, fontSize = 32.sp)
            Key.Backspace -> Icon(
                painterResource(R.drawable.ic_backspace),
                stringResource(R.string.pin_backspace),
                tint = Color.White,
                modifier = Modifier.size(32.dp),
            )
            Key.Cancel -> Text(stringResource(R.string.pin_cancel), color = Color.White, fontSize = 17.sp)
        }
    }
}

private const val PIN_DIGITS = 4
private const val PIN_IDLE_CLOSE_MS = 20_000L
private const val SHAKE_MS = 400
private val KEY_SIZE = 76.dp
private val TEXT_WIDTH = 280.dp
