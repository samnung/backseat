package app.backseat.remote.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.backseat.protocol.Command
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.Haptics
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.Transport
import androidx.compose.runtime.collectAsState
import app.backseat.remote.nas.NasPanel
import app.backseat.remote.videos.PhoneVideo
import app.backseat.remote.videos.VideoSync
import kotlinx.coroutines.launch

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
    /** Plays the videos of `vm.videoSync`; needed wherever the view model has one. */
    videoPlayer: VideoPlayer? = null,
    /** Picks videos for `vm.videoSync`; without it none can be added here. */
    videoAdder: VideoAdder? = null,
    /** Told when a video of this phone opens and closes, for what only the host can do about the system around it. */
    onWatching: (Boolean) -> Unit = {},
    systemBack: @Composable (enabled: Boolean, onBack: () -> Unit) -> Unit = { _, _ -> },
) {
    BackseatTheme(dark) { Screens(vm, haptics, videoPlayer, videoAdder, onWatching, systemBack) }
}

@Composable
private fun Screens(vm: RemoteViewModel, haptics: Haptics, videoPlayer: VideoPlayer?, videoAdder: VideoAdder?, onWatching: (Boolean) -> Unit, systemBack: @Composable (Boolean, () -> Unit) -> Unit) {
    val ui by vm.ui.collectAsState()
    val cameraFrame by vm.cameraFrame.collectAsState()
    val sound by vm.sound.collectAsState()
    var onVideos by remember { mutableStateOf(false) }
    val connected = ui.status == ConnectionStatus.Connected

    /** The Videos screen shows this phone's videos rather than the player's; without a connection it always does. */
    var phoneChosen by remember { mutableStateOf(false) }
    val sync = vm.videoSync

    /** The video of this phone that is open, over everything else: nothing the connection does may take it away from the child. */
    var watching by remember { mutableStateOf<Watched?>(null) }
    /** Where the videos of this phone were left, for as long as the app runs. */
    val positions = remember { mutableMapOf<String, Long>() }
    LaunchedEffect(watching != null) { onWatching(watching != null) }
    val onPhone = sync != null && (phoneChosen || !connected)

    // The player answers about its NAS over Wi-Fi only.
    var nasChosen by remember { mutableStateOf(false) }
    val nasThere = connected && ui.transport == Transport.WiFi && ui.player?.fetchesFromNas == true
    LaunchedEffect(onVideos) { if (!onVideos) nasChosen = false }
    // A sign-in being filled in stays: a password manager's own page covers the app, which leaves the player
    // for that long, and what it fills in needs the field to be there still.
    val nasUi by vm.nas.ui.collectAsState()
    val fillingIn = onVideos && nasChosen && nasUi.status.let { it != null && it.address == null }

    // Leaving Connected while the player's list is open goes back to the driving screen.
    LaunchedEffect(connected, fillingIn) { if (!connected && !phoneChosen && !fillingIn) onVideos = false }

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

    val showsVideos = onVideos && (connected || sync != null)
    val showsNas = fillingIn || showsVideos && !onPhone && nasChosen
    val leaveNas = { if (connected) nasChosen = false else onVideos = false }
    systemBack(showsVideos || showsNas) {
        when {
            watching != null -> Unit // only the long press closes it
            showsNas -> leaveNas()
            else -> onVideos = false
        }
    }

    val places: (@Composable () -> Unit)? = if (sync == null || !connected) null else ({
        VideoPlaces(onPhone) { haptics.tick(); phoneChosen = it }
    })

    val open = watching
    if (open != null && videoPlayer != null) {
        PhonePlayerScreen(open.among, open.video, videoPlayer, positions, haptics::tick, onClose = { watching = null })
    } else if (showsNas) {
        Nas(vm.nas, haptics, onBack = { haptics.tick(); leaveNas() })
    } else if (showsVideos && sync != null && onPhone) {
        PhoneVideos(sync, haptics, { watching = it }, videoAdder, thumbs, places, onBack = { haptics.tick(); onVideos = false })
    } else if (showsVideos) {
        VideosScreen(
            ui = ui,
            thumb = { vm.thumb(it) },
            onCommand = send,
            onBack = { onVideos = false }, // after a row tap: that press already ticked in `send`
            onBackButton = { haptics.tick(); onVideos = false },
            thumbs = thumbs,
            places = places,
            onNas = if (nasThere) ({ haptics.tick(); nasChosen = true }) else null,
        )
    } else {
        MainScreen(
            ui = ui,
            cameraFrame = cameraFrame,
            onCommand = send,
            onVideos = { haptics.tick(); phoneChosen = !connected; onVideos = true },
            thumbs = thumbs, // the same cache as the Videos screen
            onCode = { haptics.tick(); vm.submitCode(it) },
            sound = sound,
            onSound = { haptics.tick(); vm.setSound(it) },
            ownVideos = sync != null,
        )
    }
}

@Composable
private fun Nas(panel: NasPanel, haptics: Haptics, onBack: () -> Unit) {
    val ui by panel.ui.collectAsState()
    LaunchedEffect(panel) { panel.run() }
    val actions = remember(panel) {
        object : NasActions {
            override fun signIn(address: String, share: String, user: String, password: String) { haptics.tick(); panel.signIn(address, share, user, password) }
            override fun look(path: String) { haptics.tick(); panel.look(path) }
            override fun choose() { haptics.tick(); panel.choose() }
            override fun stopChoosing() { haptics.tick(); panel.stopChoosing() }
            override fun want(show: String, wanted: Boolean) { haptics.tick(); panel.want(show, wanted) }
            override fun forget() { haptics.tick(); panel.forget() }
        }
    }
    NasScreen(ui, actions, onBack)
}

@Composable
private fun PhoneVideos(sync: VideoSync, haptics: Haptics, onPlay: (Watched) -> Unit, adder: VideoAdder?, playerThumbs: Thumbs, places: (@Composable () -> Unit)?, onBack: () -> Unit) {
    val videos by sync.phone.videos.collectAsState()
    val status by sync.status.collectAsState()
    val playerOnly by sync.playerOnly.collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    val thumbs = remember(sync) { Thumbs(fetch = { path -> sync.phone.videos.value?.find { it.path == path }?.let { sync.phone.thumb(it) } }) }
    DisposableEffect(thumbs) { onDispose { thumbs.close() } }
    LaunchedEffect(sync) { sync.phone.tryRefresh() } // the Files app may have changed the folder
    PhoneVideosScreen(
        videos = videos,
        status = status,
        thumbs = thumbs,
        onPlay = { haptics.tick(); onPlay(Watched(it, videos.orEmpty())) },
        onRemove = { haptics.tick(); scope.launch { sync.remove(it) } },
        onSync = { haptics.tick(); sync.choose(it) },
        onCopyNow = { haptics.tick(); sync.copyNow() },
        onBackButton = onBack,
        places = places,
        adder = adder,
        playerOnly = playerOnly,
        playerThumbs = playerThumbs,
        onSkip = { marks, skip -> haptics.tick(); sync.skip(marks, skip) },
    )
}

/** The [video] that was tapped, [among] the videos there were then. */
private class Watched(val video: PhoneVideo, val among: List<PhoneVideo>)

/** The last host that was connected; written during composition, the same value whenever it runs again. */
private class LastHost {
    var value: String? = null
}
