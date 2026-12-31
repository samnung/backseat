package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.backseat.remote.videos.SyncStatus
import app.backseat.remote.videos.SyncWait
import kotlinx.coroutines.flow.MutableStateFlow
import app.backseat.remote.CodeNote
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.SoundStatus
import app.backseat.remote.Transport
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Path
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test

/**
 * Renders the screens to PNG files for a person to look at, at 3x. Skipped unless the environment
 * variable `BACKSEAT_RENDERS` names the output directory, so the normal test run writes nothing:
 *
 *     BACKSEAT_RENDERS=/some/dir ./gradlew :remote:jvmTest --tests '*RenderScreens*'
 */
@OptIn(ExperimentalTestApi::class)
class RenderScreens {
    private val out = System.getenv("BACKSEAT_RENDERS")?.takeIf { it.isNotBlank() }?.let(::File)

    private fun render(
        name: String,
        w: Int,
        h: Int,
        waitFor: List<String> = emptyList(),
        act: SkikoComposeUiTest.() -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        val scale = 3f
        runSkikoComposeUiTest(Size(w * scale, h * scale), Density(scale)) {
            setContent { Box(Modifier.size(w.dp, h.dp)) { content() } }
            act()
            for (tag in waitFor) {
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            }
            waitForIdle()
            val png = Image.makeFromBitmap(captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(out, "$name.png").writeBytes(png)
        }
    }

    @Test fun renderAll() {
        assumeTrue("set BACKSEAT_RENDERS to render", out != null)
        out!!.mkdirs()
        val scene = sceneJpeg(sky = 0xFF8FCBEA.toInt(), hill = 0xFF5FA455.toInt())
        val thumbs = Thumbs({ scene })
        val locked = connected(playing(title = "Farm animals 03", playing = true, locked = true, volume = 4, brightness = 7, positionMs = 252_000, durationMs = 890_000, batteryPercent = 82))

        for (dark in listOf(false, true)) {
            val theme = if (dark) "dark" else "light"
            render("main-portrait-$theme", 393, 759, listOf("top_thumb")) {
                BackseatTheme(dark) { MainScreen(locked, null, {}, {}, thumbs) }
            }
            render("videos-$theme", 393, 759, listOf("thumb_image_v1")) {
                BackseatTheme(dark) { VideosScreen(videosState(), { scene }, {}, {}, thumbs = thumbs) }
            }
        }
        render("main-landscape-dark", 734, 372, listOf("top_thumb")) {
            BackseatTheme(true) { MainScreen(locked, null, {}, {}, thumbs) }
        }
        render("main-landscape-light-667x375", 667, 375, listOf("top_thumb")) {
            BackseatTheme(false) { MainScreen(locked, null, {}, {}, thumbs) }
        }
        val camera = sceneJpeg(sky = 0xFF6E7B8C.toInt(), hill = 0xFF3B4250.toInt(), width = 640, height = 480)
        val withCamera = connected(playing(cameraOn = true, sleeping = true, locked = true, volume = 9, brightness = 2).copy(night = true, nightAvailable = true, soundAvailable = true))
        render("main-camera-375x647-light", 375, 647, listOf("camera_view")) {
            BackseatTheme(false) { MainScreen(withCamera, camera, {}, {}, thumbs, sound = SoundStatus.On) }
        }
        render("main-sound-landscape-dark", 667, 375, listOf("camera_view")) {
            BackseatTheme(true) { MainScreen(withCamera, camera, {}, {}, thumbs, sound = SoundStatus.Off) }
        }
        render("main-muted-375x647-light", 375, 647, listOf("camera_view")) {
            BackseatTheme(false) { MainScreen(withCamera, camera, {}, {}, thumbs, sound = SoundStatus.Muted) }
        }
        render("main-muted-320x568-light", 320, 568, listOf("camera_view")) {
            BackseatTheme(false) { MainScreen(withCamera, camera, {}, {}, thumbs, sound = SoundStatus.Muted) }
        }
        render("main-muted-landscape-dark", 667, 375, listOf("camera_view")) {
            BackseatTheme(true) { MainScreen(withCamera, camera, {}, {}, thumbs, sound = SoundStatus.Muted) }
        }
        render("main-no-sound-375x647-dark", 375, 647) {
            BackseatTheme(true) { MainScreen(RemoteUiState(ConnectionStatus.NotConnected), null, {}, {}, sound = SoundStatus.Lost) }
        }
        render("main-sound-camera-off-375x647-light", 375, 647, listOf("top_thumb")) {
            BackseatTheme(false) { MainScreen(connected(playing().copy(soundAvailable = true)), null, {}, {}, thumbs, sound = SoundStatus.Off) }
        }
        render("main-not-connected-light", 393, 759) {
            BackseatTheme(false) { MainScreen(RemoteUiState(ConnectionStatus.Searching), null, {}, {}) }
        }
        render("main-version-mismatch-dark", 393, 759) {
            BackseatTheme(true) { MainScreen(RemoteUiState(ConnectionStatus.VersionMismatch), null, {}, {}) }
        }
        render("main-not-connected-landscape-light-667x375", 667, 375) {
            BackseatTheme(false) { MainScreen(RemoteUiState(ConnectionStatus.NotConnected), null, {}, {}) }
        }
        render("main-not-connected-light-320x700", 320, 700) {
            BackseatTheme(false) { MainScreen(RemoteUiState(ConnectionStatus.NotConnected), null, {}, {}) }
        }
        render("main-nothing-loaded-light-375x647", 375, 647) {
            BackseatTheme(false) { MainScreen(connected(playing(videoId = null, title = null, positionMs = 0, durationMs = 0)), null, {}, {}) }
        }
        val overBluetooth = locked.copy(transport = Transport.Bluetooth)
        val pair = RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.PairThisPhone)
        val enter = RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.EnterCode)
        val noMatch = enter.copy(codeNote = CodeNote.NoMatch)
        fun SkikoComposeUiTest.tap(digits: String) { for (d in digits) onNodeWithTag("key_$d").performClick() }
        for (dark in listOf(false, true)) {
            val theme = if (dark) "dark" else "light"
            render("main-bluetooth-$theme", 393, 759) { BackseatTheme(dark) { MainScreen(overBluetooth, null, {}, {}, thumbs) } }
            render("main-pair-this-phone-$theme", 393, 759) { BackseatTheme(dark) { MainScreen(pair, null, {}, {}) } }
            render("main-enter-code-$theme", 393, 759) { BackseatTheme(dark) { MainScreen(enter, null, {}, {}) } }
            render("main-enter-code-3-digits-$theme", 393, 759, act = { tap("481") }) { BackseatTheme(dark) { MainScreen(enter, null, {}, {}) } }
            // The sixth digit sent: the view model then says Pairing, and the places stay filled.
            var tried by mutableStateOf(enter)
            render("main-pairing-$theme", 393, 759, act = { tap("481926"); tried = enter.copy(pairing = PairingHint.Pairing) }) {
                BackseatTheme(dark) { MainScreen(tried, null, {}, {}) }
            }
            // The code did not match: empty again, with the note.
            var after by mutableStateOf(enter)
            render("main-no-match-$theme", 393, 759, act = { tap("481926"); after = enter.copy(pairing = PairingHint.Pairing); waitForIdle(); after = noMatch }) {
                BackseatTheme(dark) { MainScreen(after, null, {}, {}) }
            }
        }
        render("main-bluetooth-light-375x647", 375, 647) { BackseatTheme(false) { MainScreen(overBluetooth, null, {}, {}, thumbs) } }
        render("main-bluetooth-landscape-light-667x375", 667, 375) { BackseatTheme(false) { MainScreen(overBluetooth, null, {}, {}, thumbs) } }
        render("main-pair-this-phone-light-320x700", 320, 700) { BackseatTheme(false) { MainScreen(pair, null, {}, {}) } }
        render("main-pair-this-phone-landscape-light-667x375", 667, 375) { BackseatTheme(false) { MainScreen(pair, null, {}, {}) } }
        render("main-enter-code-light-320x568", 320, 568) { BackseatTheme(false) { MainScreen(noMatch, null, {}, {}) } }
        render("main-enter-code-dark-320x568", 320, 568) { BackseatTheme(true) { MainScreen(enter.copy(codeNote = CodeNote.NotFinished), null, {}, {}) } }
        render("main-enter-code-landscape-light-667x375", 667, 375) { BackseatTheme(false) { MainScreen(noMatch, null, {}, {}) } }
        // The player's battery: low (the warning), and charging at the same level (no warning).
        for (dark in listOf(false, true)) {
            val theme = if (dark) "dark" else "light"
            for ((name, charging) in listOf("low" to false, "charging" to true)) {
                val state = locked.copy(player = locked.player!!.copy(batteryPercent = 20, charging = charging))
                render("main-battery-$name-portrait-$theme", 393, 759, listOf("top_thumb")) {
                    BackseatTheme(dark) { MainScreen(state, null, {}, {}, thumbs) }
                }
                render("main-battery-$name-landscape-$theme-667x375", 667, 375, listOf("top_thumb")) {
                    BackseatTheme(dark) { MainScreen(state, null, {}, {}, thumbs) }
                }
            }
        }
        val full = overBluetooth.copy(player = overBluetooth.player!!.copy(batteryPercent = 100, charging = true))
        render("main-battery-100-bluetooth-light-320x700", 320, 700) { BackseatTheme(false) { MainScreen(full, null, {}, {}, thumbs) } }
        render("main-battery-100-landscape-dark-734x372", 734, 372, listOf("top_thumb")) {
            BackseatTheme(true) { MainScreen(full.copy(transport = Transport.WiFi), null, {}, {}, thumbs) }
        }
        val adder = object : VideoAdder {
            override val status = MutableStateFlow<AddStatus>(AddStatus.Idle)
            override fun fromPhotos() {}
            override fun fromFiles() {}
        }
        val limited = locked.copy(player = locked.player!!.copy(limitsEpisodes = true, episodesLeft = 2, soundAvailable = true))
        val noLimit = locked.copy(player = limited.player!!.copy(episodesLeft = null))
        val over = connected(playing(title = null, videoId = null, locked = true).copy(limitsEpisodes = true, episodesOver = true))
        for (dark in listOf(false, true)) {
            val theme = if (dark) "dark" else "light"
            render("episodes-2-$theme", 393, 759, listOf("top_thumb")) { BackseatTheme(dark) { MainScreen(limited, null, {}, {}, thumbs, sound = SoundStatus.Off) } }
            render("episodes-over-$theme", 393, 759) { BackseatTheme(dark) { MainScreen(over, null, {}, {}, thumbs, sound = SoundStatus.Off) } }
        }
        render("episodes-none-320x568", 320, 568, listOf("top_thumb")) { BackseatTheme(false) { MainScreen(noLimit, null, {}, {}, thumbs, sound = SoundStatus.Off) } }
        render("episodes-2-landscape-667x375", 667, 375, listOf("top_thumb")) { BackseatTheme(false) { MainScreen(limited, null, {}, {}, thumbs, sound = SoundStatus.Off) } }
        render("episodes-2-bluetooth-320x568", 320, 568) { BackseatTheme(false) { MainScreen(limited.copy(transport = Transport.Bluetooth), null, {}, {}, thumbs) } }
        val own = listOf(phoneVideo("Holiday.mp4"), phoneVideo("Farm animals 03.mp4", "Animals"), phoneVideo("Old film.mkv", "Animals", playable = false))
        for ((name, status) in mapOf(
            "ask" to SyncStatus.Ask(7, 3_240_000_000, 2, 450_000_000), "copying" to SyncStatus.Copying(2, 9, 1_100_000_000, 3_690_000_000, toPlayer = true),
            "same" to SyncStatus.Same(), "full" to SyncStatus.NoRoom(1_250_000_000), "hotspot" to SyncStatus.Waiting(SyncWait.Hotspot),
        )) for (dark in listOf(false, true)) {
            render("phone-$name-${if (dark) "dark" else "light"}", 393, 759, listOf("thumb_image_/m//Holiday.mp4")) {
                BackseatTheme(dark) { PhoneVideosScreen(own, status, thumbs, {}, {}, {}, {}, {}, adder) { VideoPlaces(true) {} } }
            }
        }
        val theirs = listOf(playerVideo("Long film.mp4", "Films", skipped = true), playerVideo("Short film.mp4", "Films"), playerVideo("Song.mp4"))
        for (dark in listOf(false, true)) render("phone-choose-${if (dark) "dark" else "light"}", 393, 900, listOf("thumb_image_id-Song.mp4")) {
            BackseatTheme(dark) {
                PhoneVideosScreen(own.take(1), SyncStatus.Ask(2, 2_480_000_000), thumbs, {}, {}, {}, {}, {}, adder, playerOnly = theirs) { VideoPlaces(true) {} }
            }
        }
        render("phone-choose-light-320x900", 320, 900) {
            BackseatTheme(false) { PhoneVideosScreen(emptyList(), SyncStatus.Same(1), thumbs, {}, {}, {}, {}, {}, playerOnly = theirs) }
        }
        render("phone-copying-landscape-light-667x375", 667, 375) {
            BackseatTheme(false) { PhoneVideosScreen(own, SyncStatus.Copying(2, 7, 1_100_000_000, 3_240_000_000), thumbs, {}, {}, {}, {}, {}, adder) { VideoPlaces(true) {} } }
        }
        render("phone-hotspot-light-320x568", 320, 568) {
            BackseatTheme(false) { PhoneVideosScreen(emptyList(), SyncStatus.Waiting(SyncWait.Hotspot), thumbs, {}, {}, {}, {}, {}, adder) { VideoPlaces(true) {} } }
        }
        render("videos-places-light", 393, 759, listOf("thumb_image_v1")) {
            BackseatTheme(false) { VideosScreen(videosState(), { scene }, {}, {}, thumbs = thumbs, places = { VideoPlaces(false) {} }) }
        }
        render("videos-bluetooth-light", 393, 759) {
            BackseatTheme(false) { VideosScreen(videosState().copy(transport = Transport.Bluetooth), { null }, {}, {}) }
        }
        thumbs.close()
    }

    private fun videosState() = connected(
        playing(videoId = "v3", title = "Farm animals 03", positionMs = 252_000, durationMs = 890_000),
        library(
            "Animals" to listOf(
                video("v1", "Farm animals 01").copy(durationMs = 680_000),
                video("v2", "Farm animals 02", positionMs = 350_000).copy(durationMs = 785_000),
                video("v3", "Farm animals 03").copy(durationMs = 890_000),
            ),
            "Songs" to listOf(
                video("s1", "Wheels on the bus", section = "Songs").copy(durationMs = 192_000),
                video("s2", "Old MacDonald", section = "Songs", playable = false),
            ),
        ),
    )

    /** A small landscape picture (sky, sun, two hills, a house), like the mock-ups' thumbnail. */
    private fun sceneJpeg(sky: Int, hill: Int, width: Int = 640, height: Int = 360): ByteArray {
        val surface = Surface.makeRasterN32Premul(width, height)
        val c = surface.canvas
        val fx = width / 358f
        val fy = height / 230f
        fun paint(argb: Int) = Paint().apply { color = argb; isAntiAlias = true }
        c.clear(sky)
        c.drawCircle(292 * fx, 54 * fy, 26 * fy, paint(0xFFFFE08A.toInt()))
        fun path(d: String) = Path.makeFromSVGString(d)
        c.save()
        c.scale(fx, fy)
        c.drawPath(path("M0 150 Q90 96 190 140 T358 122 V230 H0Z"), paint(0xFF7DBB6A.toInt()))
        c.drawPath(path("M0 182 Q120 140 240 176 T358 168 V230 H0Z"), paint(hill))
        c.drawPath(path("M70 150 V112 L98 92 L126 112 V150Z"), paint(0xFFD2553F.toInt()))
        c.restore()
        c.drawRect(org.jetbrains.skia.Rect.makeXYWH(90 * fx, 126 * fy, 16 * fx, 24 * fy), paint(0xFFF7F3E8.toInt()))
        return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG)!!.bytes
    }
}
