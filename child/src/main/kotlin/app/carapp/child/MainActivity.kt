package app.carapp.child

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import app.carapp.child.core.Source
import app.carapp.child.ui.DefaultSideInset
import app.carapp.child.ui.LibraryScreen
import app.carapp.child.ui.LocalSideInset
import app.carapp.child.ui.LockOverlay
import app.carapp.child.ui.PlayerScreen
import app.carapp.protocol.BRIGHTNESS_MAX
import app.carapp.protocol.Command
import app.carapp.protocol.LibraryResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The only activity: binds to [PlayerService], sets up the window (landscape, full screen, screen
 * on while playing, the app's brightness) and shows the library or the player, under the lock
 * overlay while locked. While locked it also swallows the volume and Back keys and tells the
 * service's [app.carapp.child.lock.LockGuard] when it is left.
 */
class MainActivity : ComponentActivity() {

    private var service by mutableStateOf<PlayerService.LocalBinder?>(null)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = binder as PlayerService.LocalBinder
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    // Whatever the answer, the library is rescanned: a granted video permission fills it, a denied
    // one leaves the empty state. Notifications are not asked for: playback does not need them.
    private val permissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { service?.rescan() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        hideSystemBars()

        val intent = Intent(this, PlayerService::class.java)
        startForegroundService(intent)
        bindService(intent, connection, Context.BIND_AUTO_CREATE)

        val missing = wantedPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray())

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                CompositionLocalProvider(LocalSideInset provides DefaultSideInset) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        service?.let { Screens(it) }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        service?.rescan() // on first start the service scans by itself
        if (hasWindowFocus()) service?.lockGuard?.activityBack()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBars() // bars can come back after a dialog, e.g. the permission request
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) service?.lockGuard?.activityBack()
        } else if (locked) {
            // Recents, the notification shade or a system dialog: the guard brings the app back.
            service?.lockGuard?.activityLeft()
        }
    }

    override fun onStop() {
        super.onStop()
        if (locked) service?.lockGuard?.activityLeft()
    }

    // While locked the volume, mute and Back keys do nothing, down or up. These run before the window's
    // own handling (which would change the volume). Back still goes to the back handlers: the lock
    // overlay's ignores it, and the PIN pad's closes the pad.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        if (locked && keyCode in LOCKED_KEYS) true else super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!locked || keyCode !in LOCKED_KEYS) return super.onKeyUp(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_BACK && !event.isCanceled) onBackPressedDispatcher.onBackPressed()
        return true
    }

    private val locked: Boolean get() = service?.controller?.state?.value?.locked == true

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

    private fun wantedPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    @Composable
    private fun Screens(service: PlayerService.LocalBinder) {
        val controller = service.controller
        val state by controller.state.collectAsState()

        LaunchedEffect(state.playing) {
            if (state.playing) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        LaunchedEffect(state.brightness) {
            window.attributes = window.attributes.apply {
                screenBrightness = maxOf(0.01f, state.brightness / BRIGHTNESS_MAX.toFloat())
            }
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

        val send: (Command) -> Unit = { controller.handle(it, Source.Touch) }
        if (showingLibrary) {
            library?.let { LibraryScreen(it, service.thumbnails, gridState, onPlay = { id -> send(Command.PlayVideo(id)) }) }
        } else {
            PlayerScreen(state, service.exoPlayer, send)
        }
        // Above both screens, from the first frame they are shown in.
        if (state.locked) LockOverlay(unlockWithPin = controller::unlockWithPin)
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
