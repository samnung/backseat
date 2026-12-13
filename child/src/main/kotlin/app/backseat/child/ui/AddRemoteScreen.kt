package app.backseat.child.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.backseat.child.R
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import kotlinx.coroutines.delay

/**
 * `Add a remote`: opens the pairing desk and shows its code, big. Leaving by any way (Cancel, Back,
 * the mode closing, this screen going away with parent settings) closes the desk; [onDone] goes back
 * to parent settings. It has no idle close: the parent is typing on the other phone, and the desk's
 * own two minutes end it.
 */
@Composable
internal fun AddRemoteScreen(desk: PairingDesk, registry: RemoteRegistry, onDone: () -> Unit) {
    val mode by desk.mode.collectAsState()
    var added by remember { mutableStateOf(false) }
    val done by rememberUpdatedState(onDone)

    // First, so the effects below see an open desk.
    DisposableEffect(desk) {
        desk.open()
        onDispose { desk.close() }
    }
    // The desk adds the remote to the registry before it closes, so a closed desk with a remote
    // that was not here before means it paired.
    val before = remember { registry.remotes.value.map { it.id }.toSet() }
    val closed = mode is PairingMode.Closed
    LaunchedEffect(closed) {
        // The first frame is drawn before the desk opens.
        if (!closed || desk.mode.value !is PairingMode.Closed) return@LaunchedEffect
        if (wasAdded(before, registry.remotes.value)) {
            added = true
            delay(ADDED_SHOWN_MS)
        }
        done()
    }
    BackHandler(onBack = onDone)

    ParentLayer(onIdle = null) {
        Header(stringResource(R.string.settings_add_remote)) {
            BigButton(stringResource(R.string.add_remote_cancel), onClick = onDone)
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ROW_GAP),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val open = mode as? PairingMode.Open
            if (added) {
                Text(
                    stringResource(R.string.add_remote_added),
                    color = Color.White,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 48.dp),
                )
            } else if (open != null) {
                if (open.lastFailed) {
                    Text(
                        stringResource(R.string.add_remote_failed),
                        color = Color(0xFFFFD54F),
                        fontSize = 20.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                Text(
                    groupedCode(open.code),
                    color = Color.White,
                    fontSize = 88.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 4.sp,
                    maxLines = 1,
                )
                Text(
                    stringResource(R.string.add_remote_how),
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 20.sp,
                    textAlign = TextAlign.Center,
                )
                TimeLeft(open.endsAt)
            }
        }
    }
}

/** "Time left: m:ss", on the clock the desk was built with, ticking while shown. */
@Composable
private fun TimeLeft(endsAt: Long) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(TICK_MS)
        }
    }
    val (minutes, seconds) = timeLeft(endsAt, now)
    Text(
        stringResource(R.string.add_remote_time_left, minutes, seconds),
        color = Color.White,
        fontSize = 22.sp,
    )
}

private const val ADDED_SHOWN_MS = 2_000L
private const val TICK_MS = 1_000L
