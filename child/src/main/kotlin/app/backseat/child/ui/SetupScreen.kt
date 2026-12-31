package app.backseat.child.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import app.backseat.child.R
import app.backseat.child.setup.SetupChecks
import app.backseat.child.setup.SetupItem
import app.backseat.child.setup.SetupStatus

/**
 * The one-time setup: one row per [SetupItem], each with a tick when done or one button that does
 * it (the PIN pad, a permission request, or the system screen for it). [onChanged] is called after
 * each of these comes back, so the caller reads the [status] again. [onBack] is the way back when
 * setup is run again from parent settings; null while setup is incomplete.
 */
@Composable
fun SetupScreen(
    status: SetupStatus,
    checks: SetupChecks,
    setPin: suspend (String) -> Boolean,
    onChanged: () -> Unit,
    onBack: (() -> Unit)?,
) {
    val activity = LocalActivity.current
    var pinPadOpen by remember { mutableStateOf(false) }
    // Bumped after a permission answer, so the buttons read the blocked flags again.
    var answers by remember { mutableIntStateOf(0) }
    var asking by remember { mutableStateOf<String?>(null) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asking?.let { asked ->
            // Refused with no rationale to show: the system will not show the request again.
            val blocked = !granted && activity?.shouldShowRequestPermissionRationale(asked) == false
            checks.setBlocked(asked, blocked)
        }
        asking = null
        answers++
        onChanged()
    }
    // Several permissions in one dialog (Bluetooth's two): blocked once any refused one has no rationale left.
    var askingAll by remember { mutableStateOf<List<String>>(emptyList()) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val asked = askingAll
        if (asked.isNotEmpty()) {
            val blocked = asked.any { name ->
                results[name] != true && activity?.shouldShowRequestPermissionRationale(name) == false
            }
            checks.setBlocked(asked.first(), blocked)
        }
        askingAll = emptyList()
        answers++
        onChanged()
    }
    val systemScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onChanged() }
    // Declined (or no longer shown by the system): the next press opens the home settings instead.
    val homeRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        checks.setBlocked(SetupChecks.HOME_REQUEST, result.resultCode != Activity.RESULT_OK)
        answers++
        onChanged()
    }

    fun openSystemScreen(intent: Intent) {
        try {
            systemScreen.launch(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w("Backseat", "no screen for $intent", e)
            systemScreen.launch(checks.appDetailsIntent())
        }
    }

    fun requestPermission(name: String) {
        asking = name
        permission.launch(name)
    }

    fun requestPermissions(names: List<String>) {
        askingAll = names
        permissions.launch(names.toTypedArray())
    }

    // Back is always handled here, never by the player or library under setup: it returns to parent
    // settings when setup was run again, and does nothing during the first setup.
    BackHandler { onBack?.invoke() }
    ParentLayer(
        onIdle = onBack,
        overlay = {
            if (pinPadOpen) {
                NewPinPads(
                    setPin = setPin,
                    onDone = {
                        pinPadOpen = false
                        onChanged()
                    },
                    onCancel = { pinPadOpen = false },
                )
            }
        },
    ) {
        Header(stringResource(R.string.setup_title)) {
            if (onBack != null) BigButton(stringResource(R.string.setup_back), onClick = onBack)
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ROW_GAP),
        ) {
            // Rebuilt after a permission answer, which may have blocked a request.
            key(answers) {
                SetupItem.entries.forEach { item ->
                val row = rowFor(item, checks)
                SetupRow(
                    title = stringResource(row.title),
                    purpose = stringResource(row.purpose),
                    done = status.isDone(item),
                    button = stringResource(row.button),
                    onClick = {
                        when (val action = row.action) {
                            RowAction.Pin -> pinPadOpen = true
                            is RowAction.Permission -> requestPermission(action.name)
                            is RowAction.Permissions -> requestPermissions(action.names)
                            is RowAction.Screen -> openSystemScreen(action.intent)
                            is RowAction.HomeRequest -> try {
                                homeRequest.launch(action.intent)
                            } catch (e: ActivityNotFoundException) {
                                Log.w("Backseat", "no home request screen", e)
                                openSystemScreen(checks.homeIntent())
                            }
                        }
                    },
                )
                }
            }
        }
    }
}

private sealed interface RowAction {
    data object Pin : RowAction
    data class Permission(val name: String) : RowAction
    data class Permissions(val names: List<String>) : RowAction
    data class Screen(val intent: Intent) : RowAction
    data class HomeRequest(val intent: Intent) : RowAction
}

private class Row(val title: Int, val purpose: Int, val button: Int, val action: RowAction)

private fun rowFor(item: SetupItem, checks: SetupChecks): Row = when (item) {
    SetupItem.Pin -> Row(R.string.setup_pin, R.string.setup_pin_why, R.string.setup_set_pin, RowAction.Pin)
    SetupItem.Videos -> permissionRow(R.string.setup_videos, R.string.setup_videos_why, SetupChecks.VIDEO_PERMISSION, checks)
    SetupItem.Camera -> permissionRow(R.string.setup_camera, R.string.setup_camera_why, SetupChecks.CAMERA_PERMISSION, checks)
    SetupItem.Microphone ->
        permissionRow(R.string.setup_microphone, R.string.setup_microphone_why, SetupChecks.MICROPHONE_PERMISSION, checks)
    SetupItem.Overlay ->
        Row(R.string.setup_overlay, R.string.setup_overlay_why, R.string.setup_allow, RowAction.Screen(checks.overlayIntent()))
    SetupItem.Home -> {
        val request = checks.homeRequestIntent()?.takeUnless { checks.isBlocked(SetupChecks.HOME_REQUEST) }
        val action = if (request != null) RowAction.HomeRequest(request) else RowAction.Screen(checks.homeIntent())
        Row(R.string.setup_home, R.string.setup_home_why, R.string.setup_choose, action)
    }
    SetupItem.Battery ->
        Row(R.string.setup_battery, R.string.setup_battery_why, R.string.setup_allow, RowAction.Screen(checks.batteryIntent()))
    SetupItem.Bluetooth -> {
        val names = SetupChecks.BLUETOOTH_PERMISSIONS
        if (checks.isBlocked(names.first())) {
            Row(R.string.setup_bluetooth, R.string.setup_bluetooth_why, R.string.setup_open_settings, RowAction.Screen(checks.appDetailsIntent()))
        } else {
            Row(R.string.setup_bluetooth, R.string.setup_bluetooth_why, R.string.setup_allow, RowAction.Permissions(names))
        }
    }
}

/** Asks with the system's dialog, or, once the system no longer shows it, opens the app's settings page. */
/** The row's name, as setup shows it; parent settings lists lost rows by it too. */
internal val SetupItem.title: Int
    get() = when (this) {
        SetupItem.Pin -> R.string.setup_pin
        SetupItem.Videos -> R.string.setup_videos
        SetupItem.Camera -> R.string.setup_camera
        SetupItem.Microphone -> R.string.setup_microphone
        SetupItem.Overlay -> R.string.setup_overlay
        SetupItem.Home -> R.string.setup_home
        SetupItem.Battery -> R.string.setup_battery
        SetupItem.Bluetooth -> R.string.setup_bluetooth
    }

private fun permissionRow(title: Int, purpose: Int, name: String, checks: SetupChecks): Row =
    if (checks.isBlocked(name)) {
        Row(title, purpose, R.string.setup_open_settings, RowAction.Screen(checks.appDetailsIntent()))
    } else {
        Row(title, purpose, R.string.setup_allow, RowAction.Permission(name))
    }

@Composable
private fun SetupRow(title: String, purpose: String, done: Boolean, button: String, onClick: () -> Unit) {
    ParentRow {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Medium)
            Text(
                purpose,
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (done) Tick(stringResource(R.string.setup_done)) else BigButton(button, onClick = onClick)
    }
}
