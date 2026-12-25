package app.backseat.remote.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.backseat.protocol.Command
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.Haptics
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.Transport
import androidx.compose.runtime.collectAsState

/**
 * Both screens and the move between them. The platform host calls `vm.start()` and `vm.stop()`;
 * this only reads `vm.ui`, `vm.cameraFrame` and `vm.sound` and passes presses on, each with a haptic tick.
 * Light or [dark] as the system is set; there is no switch in the app.
 *
 * [systemBack] is the platform's own Back (Android's gesture and key): the host gives a composable that
 * routes it to `onBack` while `enabled`. It is enabled only on the Videos screen, where it does what the
 * on-screen back key does; on the main screen Back stays the system's. iOS and desktop have none.
 */
@Composable
fun RemoteApp(
    vm: RemoteViewModel,
    haptics: Haptics,
    dark: Boolean = isSystemInDarkTheme(),
    systemBack: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
) {
    BackseatTheme(dark) { Screens(vm, haptics, systemBack) }
}

@Composable
private fun Screens(vm: RemoteViewModel, haptics: Haptics, systemBack: @Composable (Boolean, () -> Unit) -> Unit) {
    val ui by vm.ui.collectAsState()
    val cameraFrame by vm.cameraFrame.collectAsState()
    val sound by vm.sound.collectAsState()
    var onVideos by remember { mutableStateOf(false) }
    val connected = ui.status == ConnectionStatus.Connected

    // Leaving Connected while the list is open goes back to the driving screen.
    LaunchedEffect(connected) { if (!connected) onVideos = false }

    val send: (Command) -> Unit = { haptics.tick(); vm.send(it) }

    // Thumbnails belong to one host: a new one starts empty. The same host coming back (the app was
    // left and opened again, the link dropped) keeps them; while none is connected the cache waits.
    val lastHost = remember { LastHost() }
    if (connected) vm.host?.let { lastHost.value = it }
    val wifiThumbs = remember(lastHost.value) { Thumbs(fetch = { vm.thumb(it) }) }
    DisposableEffect(wifiThumbs) { onDispose { wifiThumbs.close() } }
    // Over Bluetooth there are none, not even the ones kept from Wi-Fi: every row has the same plain look.
    val noThumbs = remember { Thumbs(fetch = { null }) }
    DisposableEffect(noThumbs) { onDispose { noThumbs.close() } }
    val thumbs = if (ui.transport == Transport.Bluetooth) noThumbs else wifiThumbs

    systemBack(onVideos && connected) { onVideos = false }

    if (onVideos && connected) {
        VideosScreen(
            ui = ui,
            thumb = { vm.thumb(it) },
            onCommand = send,
            onBack = { onVideos = false }, // after a row tap: that press already ticked in `send`
            onBackButton = { haptics.tick(); onVideos = false },
            thumbs = thumbs,
        )
    } else {
        MainScreen(
            ui = ui,
            cameraFrame = cameraFrame,
            onCommand = send,
            onVideos = { haptics.tick(); onVideos = true },
            thumbs = thumbs, // the same cache as the Videos screen
            onCode = { haptics.tick(); vm.submitCode(it) },
            sound = sound,
            onSound = { haptics.tick(); vm.setSound(it) },
        )
    }
}

/** The last host that was connected; written during composition, the same value whenever it runs again. */
private class LastHost {
    var value: String? = null
}
