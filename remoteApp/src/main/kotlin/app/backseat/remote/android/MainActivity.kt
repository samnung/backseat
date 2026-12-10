package app.backseat.remote.android

import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import app.backseat.remote.AndroidRemote
import app.backseat.remote.WindowKeepAwake
import app.backseat.remote.bluetoothSupported
import app.backseat.remote.missingBluetoothPermissions
import app.backseat.remote.net.developmentHost

/**
 * The only activity: the shared remote, edge to edge, light or dark as the system is set, in either
 * orientation (rotation and dark mode are handled in place, so the connection survives them). As on
 * the iPhone, the remote runs only while the activity is in front: it starts on resume and stops on
 * pause, so every opening connects afresh, and the screen stays on meanwhile.
 *
 * Development: in a debuggable build, the string extra [EXTRA_HOST] is the only host (see the README's
 * "Running without phones"); a release build ignores it.
 */
class MainActivity : ComponentActivity() {
    private lateinit var remote: AndroidRemote
    private val keepAwake by lazy { WindowKeepAwake(window) }

    /** Nothing to do with the answer here: the next resume (when the dialog closes) reads it. */
    private val askForBluetooth = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        remote = AndroidRemote(this, developmentHost(intent.getStringExtra(EXTRA_HOST), debuggable))
        setContent { remote.Content() }
        if (remote.usesBluetooth) askForBluetoothOnce()
    }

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
    }

    override fun onPause() {
        remote.pause()
        keepAwake.set(false)
        super.onPause()
    }

    override fun onDestroy() {
        remote.close()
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
