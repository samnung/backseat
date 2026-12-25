package app.backseat.remote.android

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import app.backseat.remote.AndroidRemote
import app.backseat.remote.SoundStatus
import app.backseat.remote.WindowKeepAwake
import app.backseat.remote.bluetoothSupported
import app.backseat.remote.missingBluetoothPermissions
import app.backseat.remote.net.developmentHost
import kotlinx.coroutines.launch

/**
 * The only activity: the shared remote, edge to edge, light or dark as the system is set, in either
 * orientation (rotation and dark mode are handled in place, so the connection survives them). As on
 * the iPhone, the remote runs only while the activity is in front: it starts on resume and stops on
 * pause, so every opening connects afresh, and the screen stays on meanwhile. With the sound of the car
 * on it goes on listening after pause, for which [SoundService] runs for as long as the sound is on.
 *
 * Development: in a debuggable build, the string extra [EXTRA_HOST] is the only host (see the README's
 * "Running without phones"); a release build ignores it.
 */
class MainActivity : ComponentActivity() {
    private lateinit var remote: AndroidRemote
    private val keepAwake by lazy { WindowKeepAwake(window) }

    /** Nothing to do with the answer here: the next resume (when the dialog closes) reads it. */
    private val askForBluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    /**
     * Whatever the answer, the sound plays; without the permission it has no notification to turn it off
     * from. The one the service came with was refused, so once allowed it is shown again.
     */
    private val askForNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed && soundOn(remote.sound.value)) SoundService.show(this, lost = remote.sound.value == SoundStatus.Lost)
    }

    private val turnSoundOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = remote.turnSoundOff()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        remote = AndroidRemote(this, developmentHost(intent.getStringExtra(EXTRA_HOST), debuggable))
        setContent { remote.Content(toBackground = { moveTaskToBack(true) }) }
        ContextCompat.registerReceiver(this, turnSoundOff, IntentFilter(SoundService.ACTION_TURN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        lifecycleScope.launch { followSound() }
        if (remote.usesBluetooth) askForBluetoothOnce()
    }

    /** Runs [SoundService] exactly while the sound is on; it can only be turned on in front. */
    private suspend fun followSound() {
        var running = false
        remote.sound.collect { sound ->
            val on = soundOn(sound)
            if (on && !running) {
                SoundService.start(this, lost = false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askForNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else if (on) {
                SoundService.show(this, lost = sound == SoundStatus.Lost)
            } else if (running) {
                SoundService.stop(this)
            }
            running = on
        }
    }

    private fun soundOn(sound: SoundStatus?) = sound != null && sound != SoundStatus.Off

    /**
     * Android 12+ with Bluetooth LE: asks for "Nearby devices" once, at the first start. Whatever the
     * answer, it is never asked again; without it the remote is Wi-Fi only and says nothing about it.
     */
    private fun askForBluetoothOnce() {
        if (!bluetoothSupported(this)) return
        val missing = missingBluetoothPermissions(this)
        if (missing.isEmpty()) return
        val preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        if (preferences.getBoolean(ASKED_FOR_BLUETOOTH, false)) return
        preferences.edit { putBoolean(ASKED_FOR_BLUETOOTH, true) }
        askForBluetooth.launch(missing.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        keepAwake.set(true)
        remote.resume()
        // Should Android have refused the service or ended it meanwhile, the sound needs it before the app is left again.
        val sound = remote.sound.value
        if (soundOn(sound)) SoundService.start(this, lost = sound == SoundStatus.Lost)
    }

    override fun onPause() {
        remote.pause()
        keepAwake.set(false)
        super.onPause()
    }

    override fun onDestroy() {
        unregisterReceiver(turnSoundOff)
        remote.close()
        SoundService.stop(this)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The system bars' icons follow light and dark; Compose recomposes by itself.
        enableEdgeToEdge()
    }

    companion object {
        /** `adb shell am start -S -n app.backseat.remote/.android.MainActivity --es backseat.host 10.0.2.2` */
        const val EXTRA_HOST = "backseat.host"
        private const val PREFERENCES = "activity"
        private const val ASKED_FOR_BLUETOOTH = "askedForBluetooth"
    }
}
