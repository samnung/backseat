package app.backseat.child

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.backseat.child.core.Source
import app.backseat.child.lock.PinAttempts
import app.backseat.child.setup.SetupChecks
import app.backseat.child.setup.SetupStatus
import app.backseat.child.setup.completedOnce
import app.backseat.child.ui.Cover
import app.backseat.child.ui.LibraryScreen
import app.backseat.child.ui.LocalSideInset
import app.backseat.child.ui.EpisodesOverOverlay
import app.backseat.child.ui.LockOverlay
import app.backseat.child.ui.ParentEntry
import app.backseat.child.ui.ParentSettingsScreen
import app.backseat.child.ui.PlayerScreen
import app.backseat.child.ui.SetupScreen
import app.backseat.child.ui.SideMargin
import app.backseat.child.ui.SleepOverlay
import app.backseat.child.ui.sleepLightWindow
import app.backseat.child.ui.DIMMEST_WINDOW
import app.backseat.child.ui.coverOf
import app.backseat.child.ui.screensGetBack
import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The only activity, and the phone's home screen: binds to [PlayerService], sets up the window
 * (landscape, full screen, shown over the keyguard, screen on while playing, the app's brightness)
 * and shows the library or the player, under the lock overlay while locked and under the black Sleep
 * overlay while sleeping. While unlocked, the setup screen covers them until setup is complete (or when
 * run again), and parent settings open from the corner hold. While locked it also swallows the volume and Back keys and tells the service's
 * [app.backseat.child.lock.LockGuard] when it is left.
 */
class MainActivity : ComponentActivity() {

    private var service by mutableStateOf<PlayerService.LocalBinder?>(null)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = binder as PlayerService.LocalBinder
            onBound(binder)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            unboundBack.isEnabled = true
        }
    }

    /**
     * Until the service is bound nobody knows whether the phone is locked, so Back does nothing (the
     * keys are swallowed too, see [keysSwallowed]). The screens' own back handlers come later and win.
     */
    private val unboundBack = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = Unit
    }

    /** Wrong PINs, shared by the lock's pad and the parent-settings entry, so one cool-down holds for both. */
    private val pinAttempts = PinAttempts(clock = SystemClock::elapsedRealtime)
    private var setupChecks: SetupChecks? = null

    /** Null until the service is bound; read again on every resume and whenever setup changes something. */
    private var setupStatus by mutableStateOf<SetupStatus?>(null)

    /** Setup has been completed once (stored); read with [setupStatus]. */
    private var setupDoneOnce by mutableStateOf(false)

    /** Raised when the app is seen again, as after the screen was off: the note after the last episode shows anew. */
    private var screenOns by mutableIntStateOf(0)
    private var sideInsetDp by mutableIntStateOf(SideMargin.DEFAULT_DP)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A play command from a remote turns the screen on and brings this activity up, over the keyguard.
        // (Notifications are never asked for: playback does not need them.)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge()
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        hideSystemBars()
        onBackPressedDispatcher.addCallback(this, unboundBack)

        val intent = Intent(this, PlayerService::class.java)
        startForegroundService(intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CompositionLocalProvider(
                    LocalSideInset provides sideInsetDp.dp,
                    LocalContentColor provides Color.White, // a press shows in this colour; the default is black, on black
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        service?.let { Screens(it) }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        screenOns++
        // Here, not in onResume: the shade or a system dialog pauses and resumes the activity (and so
        // does every try of the lock guard) without stopping it, and none of that changes the videos.
        service?.rescan() // on first start the service scans by itself
    }

    override fun onResume() {
        super.onResume()
        if (hasWindowFocus()) service?.lockGuard?.activityBack()
        service?.appInFront()
        // A turn between the two landscapes changes no configuration; only the display tells.
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, null)
        reportRotation()
        refreshSetup()
    }

    override fun onPause() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        super.onPause()
    }

    /** While resumed: the display's rotation changes. */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == display?.displayId) reportRotation()
        }
    }

    /** Tells the service how the display is turned; called only while the activity is in front. */
    private fun reportRotation() {
        display?.let { service?.displayRotation(it.rotation) }
    }

    private fun onBound(binder: PlayerService.LocalBinder) {
        unboundBack.isEnabled = false
        // The guard learns where the activity is now; until bound, nothing could tell it.
        if (isInFront()) binder.lockGuard.activityBack() else binder.lockGuard.activityLeft()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            binder.appInFront()
            reportRotation()
        }
        setupChecks = SetupChecks(this, binder.store)
        sideInsetDp = SideMargin.inRange(binder.store.sideInsetDp)
        refreshSetup()
    }

    /**
     * Reads the setup status again; once videos are allowed, the library is scanned with them. The
     * first complete status is remembered for good.
     */
    private fun refreshSetup() {
        val status = setupChecks?.status() ?: return
        val store = service?.store ?: return
        if (status.videoPermission && setupStatus?.videoPermission == false) service?.rescan()
        val doneOnce = completedOnce(store.setupCompletedOnce, status)
        if (doneOnce && !store.setupCompletedOnce) store.setupCompletedOnce = true
        setupDoneOnce = doneOnce
        setupStatus = status
    }

    private fun changeSideInset(dp: Int) {
        sideInsetDp = SideMargin.inRange(dp)
        service?.store?.sideInsetDp = sideInsetDp
    }

    // The guard is told every time the activity leaves or comes back, locked or not: a lock that arrives
    // while it is away (Recents, another app, the shade) must still bring it back. While unlocked this
    // costs nothing.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars() // bars can come back after a dialog, e.g. the permission request
        if (isInFront()) service?.lockGuard?.activityBack() else service?.lockGuard?.activityLeft()
    }

    override fun onStop() {
        super.onStop()
        service?.lockGuard?.activityLeft()
    }

    private fun isInFront(): Boolean = hasWindowFocus() && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    // While locked (or not yet known, before the service is bound) the volume, mute and Back keys do
    // nothing, down or up. These run before the window's own handling (which would change the volume).
    // Back still goes to the back handlers: the lock overlay's ignores it, the PIN pad's closes the pad,
    // and before binding [unboundBack] ignores it.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        if (keysSwallowed && keyCode in LOCKED_KEYS) true else super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!keysSwallowed || keyCode !in LOCKED_KEYS) return super.onKeyUp(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_BACK && !event.isCanceled) onBackPressedDispatcher.onBackPressed()
        return true
    }

    /** Locked, or not yet known: the controller is the only one who knows, and it is not bound yet. */
    private val keysSwallowed: Boolean get() = service?.controller?.state?.value?.locked ?: true

    override fun onDestroy() {
        unbindService(connection)
        service = null
        super.onDestroy()
    }

    private fun hideSystemBars() {
        val controller = window.insetsController ?: return
        controller.hide(WindowInsets.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    @Composable
    private fun Screens(service: PlayerService.LocalBinder) {
        val controller = service.controller
        val state by controller.state.collectAsState()

        val sleepLight by controller.sleepLight.collectAsState()

        // The note after the last episode keeps the screen on for as long as it shows.
        var noteShown by remember { mutableStateOf(false) }
        val noteUp = state.episodesOver && !state.sleeping && noteShown
        LaunchedEffect(state.playing, sleepLight > 0, noteUp) {
            if (state.playing || sleepLight > 0 || noteUp) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        // Asleep, state.brightness is only the level asked for; the screen follows the light itself.
        val windowBrightness = if (state.sleeping) {
            sleepLightWindow(sleepLight)
        } else {
            maxOf(DIMMEST_WINDOW, state.brightness / BRIGHTNESS_MAX.toFloat())
        }
        LaunchedEffect(windowBrightness) {
            window.attributes = window.attributes.apply { screenBrightness = windowBrightness }
        }

        // Held here, not in the library branch, so going into a video and back keeps the last
        // library on screen (no blank frame) and keeps the grid's scroll position.
        val loaded by service.libraryLoaded.collectAsState()
        val showingLibrary = state.videoId == null
        // Read again when the library changes and whenever it is shown again: Continue and positions
        // move on without a revision change. Nothing is read until the first scan is in, so a cold
        // start does not flash the empty text.
        val library by produceState<LibraryResponse?>(null, loaded, state.libraryRevision, showingLibrary) {
            if (loaded) value = withContext(Dispatchers.Default) { controller.library() }
        }
        val gridState = rememberLazyGridState()
        // The grid keeps its first visible item across a video. If that was the very top, stay at the
        // very top: otherwise a Continue tile that appears meanwhile would sit above the screen. Once
        // done, later library changes leave the grid where it is.
        var leftAtTop by remember { mutableStateOf(true) }
        LaunchedEffect(showingLibrary) {
            if (!showingLibrary) {
                leftAtTop = gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
            }
        }
        LaunchedEffect(library, showingLibrary) {
            if (showingLibrary && library != null && leftAtTop) {
                gridState.scrollToItem(0)
                leftAtTop = false
            }
        }

        // Parent screens: never while locked, and a lock from a remote closes them.
        var settingsOpen by remember { mutableStateOf(false) }
        var setupAgain by remember { mutableStateOf(false) }
        LaunchedEffect(state.locked) {
            if (state.locked) {
                settingsOpen = false
                setupAgain = false
            }
        }
        val status = setupStatus
        val checks = setupChecks
        val bluetoothOn by service.bluetoothOn.collectAsState()
        val cover = coverOf(state.sleeping, state.episodesOver, state.locked, status, setupDoneOnce, setupAgain, settingsOpen)

        val send: (Command) -> Unit = { controller.handle(it, Source.Touch) }
        ParentEntry(
            enabled = cover == Cover.None,
            attempts = pinAttempts,
            checkPin = controller::checkPin,
            onOpen = { settingsOpen = true },
        ) { entryPadOpen ->
            if (showingLibrary) {
                library?.let { LibraryScreen(it, service.thumbnails, gridState, onPlay = { id -> send(Command.PlayVideo(id)) }) }
            } else {
                // Off under any covering layer, so Back goes to that layer even when the player is
                // composed after it (a remote starts a video while setup or settings are open).
                PlayerScreen(state, service.exoPlayer, send, backEnabled = screensGetBack(cover, entryPadOpen))
            }
        }
        if (cover == Cover.Setup && status != null && checks != null) {
            SetupScreen(
                status = status,
                checks = checks,
                setPin = controller::setPin,
                onChanged = ::refreshSetup,
                // A way back whenever the library would not need it: complete, or only a later loss
                // that leaves the videos (setup was run again from parent settings).
                onBack = if (!status.needsSetup(setupDoneOnce)) ({ setupAgain = false }) else null,
            )
        }
        if (cover == Cover.Settings && checks != null) {
            ParentSettingsScreen(
                store = service.store,
                checks = checks,
                missing = status?.missing.orEmpty(),
                sideInsetDp = sideInsetDp,
                onSideInsetDp = ::changeSideInset,
                saveBattery = service.saveBattery.collectAsState().value,
                onSaveBattery = service::saveBattery,
                remotes = service.remotes,
                pairing = service.pairing,
                hasBluetooth = service.hasBluetooth,
                bluetoothAllowed = status?.bluetoothPermission == true,
                bluetoothOn = bluetoothOn,
                attempts = pinAttempts,
                checkPin = controller::checkPin,
                setPin = controller::setPin,
                onRunSetup = { setupAgain = true },
                onClose = { settingsOpen = false },
            )
        }
        // Above everything, from the first frame the screens are shown in. While locked the library
        // or player is shown under it even if setup is incomplete (only possible with a PIN set), so a
        // locked phone never offers the setup buttons. Sleep (always locked) is the lock in black.
        when (cover) {
            Cover.Sleep -> SleepOverlay(lit = sleepLight > 0, attempts = pinAttempts, unlockWithPin = controller::unlockWithPin)
            Cover.EpisodesOver -> EpisodesOverOverlay(pinAttempts, controller::unlockWithPin, screenOns, shown = { noteShown = it })
            Cover.Lock -> LockOverlay(attempts = pinAttempts, unlockWithPin = controller::unlockWithPin)
            else -> Unit
        }
    }

    private companion object {
        val LOCKED_KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_BACK,
        )
    }
}
