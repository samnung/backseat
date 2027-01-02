package app.backseat.remote

import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.NoServiceBrowser
import app.backseat.remote.net.searchPlan
import app.backseat.remote.pairing.PairingStore
import app.backseat.remote.ui.RemoteApp
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow

/**
 * The Android remote, the counterpart of the iPhone's `MainViewController`: one view model for the
 * life of the activity, confined to the main thread. The activity calls [resume] and [pause], so the
 * remote runs only while it is in front and connects afresh every time it comes back. With [sound] on
 * the sound of the car goes on meanwhile; the activity holds a foreground service for as long as it is.
 *
 * Ktor's engine is CIO, as on desktop (and in the tests): coroutine sockets with no per-host or overall
 * cap on parallel requests worth speaking of (OkHttp's dispatcher runs 64 at once and queues the rest,
 * which would hold most of a 500-host sweep back past its 1.5 s), and WebSockets without another
 * library.
 *
 * With a development [hostOverride] it is the only host: no Bonjour, no Bluetooth, and the phone's
 * networks are not read.
 */
class AndroidRemote(context: Context, hostOverride: String?) {
    private val app = context.applicationContext
    private val connector = KtorConnector(CIO.create())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val store = PreferencesHostStore(app)
    private val plan = searchPlan(hostOverride, sweep = NetworkAddresses(app)::sweep)

    /** Null with the override, as on iOS; on API 26–30 or without LE it reports itself Unsupported. */
    private val central: AndroidBleCentral? = if (plan.bluetooth) AndroidBleCentral(app) else null

    /** One pairing for both links: a code entered over either is used by both. */
    private val pairings = PairingStore(KeystoreSecretStore(app))

    private val vm = RemoteViewModel(
        connector = connector,
        discovery = Discovery(connector, plan.hosts, if (plan.browse) NsdBrowser(app) else NoServiceBrowser),
        hostStore = store,
        pairings = pairings,
        name = NAME,
        scope = scope,
        bluetooth = central?.let { BluetoothFinder(it, pairings, NAME, log = { Log.i(TAG, it) }) },
        soundOutput = AndroidSoundOutput(app),
        log = { Log.i(TAG, it) },
    )

    init {
        if (hostOverride != null) Log.i(TAG, "development host $hostOverride: no Bonjour, no Bluetooth")
    }

    /** Whether Bluetooth is used at all (no override); the activity asks for its permissions only then. */
    val usesBluetooth: Boolean get() = central != null

    /** The app came to the front: re-read Bluetooth's permissions and state, then search and connect. */
    fun resume() {
        Log.i(TAG, "resume, start")
        central?.refresh()
        vm.resume()
    }

    /** The app left the front: everything stops, Bluetooth too, but for the sound of the car if it is on. */
    fun pause() {
        Log.i(TAG, "pause")
        vm.pause()
        central?.pause()
    }

    val sound: StateFlow<SoundStatus?> get() = vm.sound

    fun turnSoundOff() = vm.setSound(false)

    /** The activity is gone for good. */
    fun close() {
        vm.stop()
        central?.close()
        scope.cancel()
        connector.close()
    }

    /** [toBackground]: puts the app away without ending it, for Back while the sound is on. */
    @Composable
    fun Content(toBackground: () -> Unit) {
        val view = LocalView.current
        val haptics = remember(view) { ViewHaptics(view) }
        val sound by vm.sound.collectAsState()
        // Before Android 12, Back ends the activity, and the sound with it. The Videos screen's own handler goes first.
        BackHandler(sound != null && sound != SoundStatus.Off, toBackground)
        // System Back on the Videos screen goes back to the main screen, as its back key does.
        RemoteApp(vm, haptics, systemBack = { enabled, onBack -> BackHandler(enabled, onBack) })
    }

    private companion object {
        const val TAG = "Backseat"

        /** How this remote introduces itself when it pairs. */
        const val NAME = "Android phone"
    }
}
