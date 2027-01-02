package app.backseat.remote

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.ComposeUIViewController
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.net.Discovery
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.NoServiceBrowser
import app.backseat.remote.pairing.PairingStore
import app.backseat.remote.pairing.SecretStore
import app.backseat.remote.ui.RemoteApp
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIViewController

/** How this remote introduces itself when it pairs. */
private const val REMOTE_NAME = "iPhone"

/**
 * One view model for the life of this view controller, confined to the main thread. It runs only
 * while the app is active: every time the app comes to the front it connects afresh, over Wi-Fi and
 * Bluetooth (CoreBluetooth calls back on the main queue, the same thread). Only the sound of the car,
 * if it is on, goes on in between, and notifications say when it cannot be heard. The pairing is kept in [secrets]: Swift passes its Keychain store.
 * [onWatching] is told when a video of this phone opens and closes.
 */
fun MainViewController(secrets: SecretStore, onWatching: (Boolean) -> Unit): UIViewController {
    val connector = KtorConnector(Darwin.create())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val override = NSProcessInfo.processInfo.environment["BACKSEAT_HOST"] as? String
    val browser = if (override.isNullOrBlank()) BonjourBrowser() else NoServiceBrowser // the override is the only host
    val discovery = Discovery(connector, discoveryHosts(override), browser)
    val store = UserDefaultsHostStore()
    // One pairing for both links: a code entered over either is used by both.
    val pairings = PairingStore(secrets)
    // The central manager itself is created when the view model first starts (that is when iOS asks
    // for Bluetooth, once). With the host override (the simulator against an emulator) there is none.
    val bluetooth = if (override.isNullOrBlank()) {
        BluetoothFinder(CoreBluetoothCentral(), pairings, REMOTE_NAME, log = { iosLog("backseat: $it") })
    } else {
        null
    }
    val videoSync = iosVideoSync(connector)
    val vm = RemoteViewModel(connector, discovery, store, pairings, name = REMOTE_NAME, scope, bluetooth = bluetooth, soundOutput = IosSoundOutput(), videoSync = videoSync, log = { iosLog("backseat: $it") })
    val keepAwake = IdleTimerKeepAwake()
    val haptics = MediumHaptics()

    /** Not merely inactive, as under Control Center: only a notification to an app in the background is shown. */
    val inBackground = MutableStateFlow(false)
    scope.launch { tellAboutSound(vm.sound, inBackground, IosSoundNotifier(noticeTexts())) }

    fun activate() {
        NSLog("backseat: active, start")
        inBackground.value = false
        keepAwake.set(true)
        vm.resume()
    }

    fun deactivate() {
        NSLog("backseat: resign")
        vm.pause()
        keepAwake.set(false)
    }

    var self: UIViewController? = null
    val videoPlayer = IosVideoPlayer(soundIsOn = { vm.sound.value.let { it != null && it != SoundStatus.Off } })
    val videoAdder = IosVideoAdder(videoSync.phone, scope, host = { self })
    return ComposeUIViewController {
        DisposableEffect(Unit) {
            val center = NSNotificationCenter.defaultCenter
            val main = NSOperationQueue.mainQueue
            val becameActive = center.addObserverForName(UIApplicationDidBecomeActiveNotification, null, main) { activate() }
            val willResign = center.addObserverForName(UIApplicationWillResignActiveNotification, null, main) { deactivate() }
            val left = center.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, main) { inBackground.value = true }
            if (UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive) activate()
            onDispose {
                center.removeObserver(becameActive)
                center.removeObserver(willResign)
                center.removeObserver(left)
                deactivate()
                vm.stop()
                scope.cancel()
                connector.close()
            }
        }
        RemoteApp(vm, haptics, videoPlayer = videoPlayer, videoAdder = videoAdder, onWatching = onWatching)
    }.also { self = it }
}
