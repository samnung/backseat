package app.backseat.child.setup

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.edit
import app.backseat.child.core.StateStore

/** The setup rows, in the order shown. A new row is a new entry here, in [SetupStatus] and in the setup screen. */
enum class SetupItem { Pin, Videos, Camera, Microphone, Overlay, Home, Battery, Bluetooth }

/**
 * What setup has done so far. Until setup has been [complete] once, the app shows the setup screen
 * instead of the library until it is; after that only for what the child's videos need ([needsSetup]).
 */
data class SetupStatus(
    val pinSet: Boolean,
    val videoPermission: Boolean,
    val cameraPermission: Boolean,
    val microphonePermission: Boolean,
    val overlayPermission: Boolean,
    val isHomeApp: Boolean,
    val batteryUnrestricted: Boolean,
    /** Both Bluetooth permissions, for remotes over Bluetooth. */
    val bluetoothPermission: Boolean,
) {
    fun isDone(item: SetupItem): Boolean = when (item) {
        SetupItem.Pin -> pinSet
        SetupItem.Videos -> videoPermission
        SetupItem.Camera -> cameraPermission
        SetupItem.Microphone -> microphonePermission
        SetupItem.Overlay -> overlayPermission
        SetupItem.Home -> isHomeApp
        SetupItem.Battery -> batteryUnrestricted
        SetupItem.Bluetooth -> bluetoothPermission
    }

    /** Every row is done. */
    val complete: Boolean get() = SetupItem.entries.all(::isDone)

    /** The rows not done, in setup order. */
    val missing: List<SetupItem> get() = SetupItem.entries.filterNot(::isDone)

    /**
     * Whether the setup screen must cover the library. Before setup has been completed once, until
     * every row is done. After that only without a PIN (the phone could not be unlocked) or without
     * the video permission (there would be no videos): a camera, microphone, overlay, home, battery or Bluetooth
     * item lost later must not take the videos away from the child, and setup is not behind the PIN.
     */
    fun needsSetup(completedOnce: Boolean): Boolean =
        if (completedOnce) !pinSet || !videoPermission else !complete
}

/** Whether setup has been completed once: [stored] from before, or [status] is complete now. Never goes back. */
fun completedOnce(stored: Boolean, status: SetupStatus): Boolean = stored || status.complete

/**
 * Reads what setup has done from the system, and builds the intents that open the system screens
 * that do the rest. Also remembers which runtime permissions the system will no longer ask for.
 */
class SetupChecks(private val context: Context, private val store: StateStore) {

    private val packageName = context.packageName
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun status() = SetupStatus(
        pinSet = store.pin != null,
        videoPermission = granted(VIDEO_PERMISSION),
        cameraPermission = granted(CAMERA_PERMISSION),
        microphonePermission = granted(MICROPHONE_PERMISSION),
        overlayPermission = Settings.canDrawOverlays(context),
        isHomeApp = isHomeApp(),
        batteryUnrestricted = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
        bluetoothPermission = BLUETOOTH_PERMISSIONS.all(::granted),
    )

    private fun granted(permission: String): Boolean {
        val granted = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        // Granted now: if it is taken away later in Android's settings, the system asks again.
        if (granted) setBlocked(permission, false)
        return granted
    }

    /**
     * Holds the home role: since Android 10 that is what the Home button opens. (Resolving the HOME
     * intent is no check: other launchers are hidden from this app, so it resolves to this app.)
     */
    private fun isHomeApp(): Boolean {
        val held = context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
        // Once home, a request declined earlier no longer matters: if the role is given away later,
        // the setup row tries the one-dialog request first again.
        if (held) setBlocked(HOME_REQUEST, false)
        return held
    }

    /**
     * True once the system has stopped showing the request for [permission] (refused twice), or, for
     * [HOME_REQUEST], once the home request came back without the role: then the setup row opens the
     * settings screen instead.
     */
    fun isBlocked(permission: String): Boolean = prefs.getBoolean(BLOCKED + permission, false)

    fun setBlocked(permission: String, blocked: Boolean) = prefs.edit { putBoolean(BLOCKED + permission, blocked) }

    /**
     * Android's own "Set as default home app?" dialog: one choice, and it returns to the app. Null
     * where the home role does not exist; then [homeIntent] does it.
     */
    fun homeRequestIntent(): Intent? =
        context.getSystemService(RoleManager::class.java)
            .takeIf { it.isRoleAvailable(RoleManager.ROLE_HOME) }
            ?.createRequestRoleIntent(RoleManager.ROLE_HOME)

    /** This app's page in Android's settings, where a blocked permission can still be allowed. */
    fun appDetailsIntent() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri())

    fun overlayIntent() = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri())

    /** Android's list of home apps: to go back to the normal launcher, and for setup where [homeRequestIntent] is not shown. */
    fun homeIntent() = Intent(Settings.ACTION_HOME_SETTINGS)

    // BatteryLife: being reachable by a remote with the screen off is the point of the app, and the
    // parent allows it once, in setup.
    @SuppressLint("BatteryLife")
    fun batteryIntent() = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri())

    fun androidSettingsIntent() = Intent(Settings.ACTION_SETTINGS)

    private fun packageUri() = Uri.fromParts("package", packageName, null)

    companion object {
        val VIDEO_PERMISSION: String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_VIDEO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
        const val CAMERA_PERMISSION: String = Manifest.permission.CAMERA
        const val MICROPHONE_PERMISSION: String = Manifest.permission.RECORD_AUDIO

        /**
         * Asked for together (one "Nearby devices" dialog). Whether the system still shows the request
         * is remembered under the first ([isBlocked]).
         */
        val BLUETOOTH_PERMISSIONS: List<String> =
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)

        /** The key under which a declined home request is remembered by [isBlocked]. */
        const val HOME_REQUEST: String = "home_role_request"

        private const val FILE = "backseat_setup"
        private const val BLOCKED = "blocked:"
    }
}
