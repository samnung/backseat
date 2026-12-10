package app.backseat.child.ui

import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.backseat.child.R
import app.backseat.child.ble.BleLink
import app.backseat.child.core.StateStore
import app.backseat.child.lock.PinAttempts
import app.backseat.child.setup.SetupChecks
import app.backseat.child.setup.SetupItem
import kotlinx.coroutines.delay

/**
 * Parent settings, opened by the corner hold and the PIN while unlocked. Closes on [onClose]: the
 * Close button, Back, [IDLE_CLOSE_MS] without a touch while on screen, or (from the caller) a lock.
 */
@Composable
fun ParentSettingsScreen(
    store: StateStore,
    checks: SetupChecks,
    /** Setup rows lost since setup was done; listed above `Run setup again`, which fixes them. */
    missing: List<SetupItem>,
    sideInsetDp: Int,
    onSideInsetDp: (Int) -> Unit,
    /** Bluetooth remotes; null on a phone without Bluetooth LE. */
    bluetooth: BleLink?,
    /** Setup's Bluetooth row is done: without it nothing about Bluetooth is offered (the note above says why). */
    bluetoothAllowed: Boolean,
    bluetoothOn: Boolean,
    attempts: PinAttempts,
    checkPin: suspend (String) -> Boolean,
    setPin: suspend (String) -> Boolean,
    onRunSetup: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var backCamera by remember { mutableStateOf(store.useBackCamera) }
    var pinStep by remember { mutableStateOf(PinChange.None) }

    BackHandler(onBack = onClose)
    ParentLayer(onIdle = onClose, overlay = { PinChangePads(pinStep, { pinStep = it }, attempts, checkPin, setPin) }) {
        Header(stringResource(R.string.settings_title)) {
            BigButton(stringResource(R.string.settings_close), onClick = onClose)
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ROW_GAP),
        ) {
            // First, where it is seen: what setup lost since it was done (the child still has the videos).
            if (missing.isNotEmpty()) {
                val names = missing.map { stringResource(it.title) }.joinToString(", ")
                Text(
                    stringResource(R.string.settings_setup_missing, names),
                    color = Color(0xFFFFD54F),
                    fontSize = 20.sp,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                )
            }
            SettingsRow(stringResource(R.string.settings_change_pin)) { pinStep = PinChange.Current }
            SettingsRow(stringResource(if (backCamera) R.string.settings_camera_back else R.string.settings_camera_front)) {
                backCamera = !backCamera
                store.useBackCamera = backCamera
            }
            // The stepper sits in the middle of the row: the margin changes at both ends alike, so
            // the buttons stay under the finger while it changes.
            ParentRow {
                Label(stringResource(R.string.settings_side_margin))
                BigButton("−", Modifier.width(STEP_BUTTON)) { onSideInsetDp(SideMargin.smaller(sideInsetDp)) }
                Text(
                    stringResource(R.string.settings_side_margin_value, sideInsetDp),
                    color = Color.White,
                    fontSize = 22.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.width(96.dp),
                )
                BigButton("+", Modifier.width(STEP_BUTTON)) { onSideInsetDp(SideMargin.larger(sideInsetDp)) }
                Spacer(Modifier.weight(1f))
            }
            if (bluetooth != null && bluetoothAllowed) BluetoothRows(bluetooth, bluetoothOn)
            SettingsRow(stringResource(R.string.settings_run_setup), onRunSetup)
            SettingsRow(stringResource(R.string.settings_change_home)) { context.open(checks.homeIntent()) }
            SettingsRow(stringResource(R.string.settings_android)) { context.open(checks.androidSettingsIntent()) }
        }
    }
}

/**
 * Bluetooth remotes: with Bluetooth off, the system's prompt to turn it on; otherwise adding one
 * (pairing mode, with the time left). Then how many there are, and forgetting them.
 */
@Composable
private fun BluetoothRows(bluetooth: BleLink, on: Boolean) {
    val context = LocalContext.current
    val endsAt by bluetooth.pairingEndsAt.collectAsState()
    val remotes by bluetooth.remotes.collectAsState()
    if (!on) {
        SettingsRow(stringResource(R.string.settings_bluetooth_turn_on)) { context.askToTurnOnBluetooth() }
    } else {
        val until = endsAt
        if (until == null) {
            SettingsRow(stringResource(R.string.settings_bluetooth_add)) { bluetooth.openPairing() }
        } else {
            var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
            LaunchedEffect(until) {
                while (true) {
                    now = SystemClock.elapsedRealtime()
                    delay(COUNTDOWN_TICK_MS)
                }
            }
            val seconds = ((until - now).coerceAtLeast(0) + 999) / 1000
            ParentRow {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.settings_bluetooth_adding, (seconds / 60).toInt(), (seconds % 60).toInt()),
                        color = Color.White,
                        fontSize = 22.sp,
                    )
                    Text(
                        stringResource(R.string.settings_bluetooth_how),
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 16.sp,
                    )
                }
                BigButton(stringResource(R.string.settings_bluetooth_stop)) { bluetooth.closePairing() }
            }
        }
    }
    ParentRow {
        Label(stringResource(R.string.settings_bluetooth_count, remotes.size))
        if (remotes.isNotEmpty()) BigButton(stringResource(R.string.settings_bluetooth_forget)) { bluetooth.forgetRemotes() }
    }
}

/** The system's "Allow Backseat to turn on Bluetooth?" prompt; needs `BLUETOOTH_CONNECT`, which setup asked for. */
private fun Context.askToTurnOnBluetooth() {
    try {
        startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
    } catch (e: SecurityException) {
        Log.w("Backseat", "cannot ask to turn on Bluetooth", e)
    } catch (e: ActivityNotFoundException) {
        Log.w("Backseat", "no screen to turn on Bluetooth", e)
    }
}

private enum class PinChange { None, Current, New }

/** `Change PIN`: the current PIN (with the shared [attempts] and their cool-down), then the new one twice. */
@Composable
private fun PinChangePads(
    step: PinChange,
    onStep: (PinChange) -> Unit,
    attempts: PinAttempts,
    checkPin: suspend (String) -> Boolean,
    setPin: suspend (String) -> Boolean,
) {
    when (step) {
        PinChange.None -> Unit
        PinChange.Current -> PinStep(
            attempts = attempts,
            check = checkPin,
            onAccepted = { onStep(PinChange.New) },
            onCancel = { onStep(PinChange.None) },
            title = stringResource(R.string.pin_current),
        )
        PinChange.New -> NewPinPads(
            setPin = setPin,
            onDone = { onStep(PinChange.None) },
            onCancel = { onStep(PinChange.None) },
        )
    }
}

/** Starts a system screen; if this phone has none for [intent], Android's settings instead. */
internal fun Context.open(intent: Intent) {
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w("Backseat", "no screen for $intent", e)
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/**
 * A full-screen, opaque layer for the parent's screens: takes every touch (none reaches the library
 * or player under it), stays inside the side inset, and calls [onIdle] after [IDLE_CLOSE_MS] without
 * a touch while the app is on screen (time spent in a system screen does not count). [overlay] (a PIN
 * pad) is drawn over the whole layer, so its touches count too.
 */
@Composable
internal fun ParentLayer(onIdle: (() -> Unit)?, overlay: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    var touches by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val resumed = lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    if (onIdle != null) {
        LaunchedEffect(touches, resumed) {
            if (!resumed) return@LaunchedEffect
            delay(IDLE_CLOSE_MS)
            onIdle()
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        touches++
                    }
                }
            }
            // Below the watcher: takes every touch that misses a control.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
    ) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = LocalSideInset.current, vertical = 8.dp),
            // Tight, so part of the fifth row shows: a hint that the list scrolls.
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
        overlay()
    }
}

@Composable
internal fun Header(title: String, end: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        end()
    }
}

/** A row at least [ROW_HEIGHT] tall, on a grey card. */
@Composable
internal fun ParentRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .clip(RoundedCornerShape(12.dp))
            .background(CARD)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** A whole row that is one button. */
@Composable
private fun SettingsRow(label: String, onClick: () -> Unit) {
    ParentRow(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) { Label(label) }
}

@Composable
private fun RowScope.Label(text: String) {
    Text(text, color = Color.White, fontSize = 22.sp, modifier = Modifier.weight(1f))
}

@Composable
internal fun BigButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .heightIn(min = 56.dp)
            .widthIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(BUTTON)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun Tick(description: String) {
    Icon(
        painterResource(R.drawable.ic_check),
        description,
        tint = Color(0xFF7BD88F),
        modifier = Modifier.size(44.dp),
    )
}

internal val ROW_HEIGHT = 72.dp
internal val ROW_GAP = 8.dp
private val STEP_BUTTON = 72.dp
private val CARD = Color.White.copy(alpha = 0.10f)
private val BUTTON = Color(0xFF2F6FD6)
private const val IDLE_CLOSE_MS = 60_000L
private const val COUNTDOWN_TICK_MS = 250L
