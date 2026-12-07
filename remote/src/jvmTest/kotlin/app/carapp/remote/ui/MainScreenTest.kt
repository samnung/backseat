package app.carapp.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.carapp.protocol.Command
import app.carapp.protocol.SEEK_STEP_MS
import app.carapp.remote.ConnectionStatus
import app.carapp.remote.RemoteUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MainScreenTest {
    private val portrait = Modifier.size(390.dp, 844.dp)

    @Test fun statusCopy() = runComposeUiTest {
        var ui by mutableStateOf(RemoteUiState(ConnectionStatus.Searching))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("status_line").assertTextEquals("Searching…")
        ui = RemoteUiState(ConnectionStatus.NotConnected)
        onNodeWithTag("status_line").assertTextEquals("Not connected — is the hotspot on?")
        ui = RemoteUiState(ConnectionStatus.VersionMismatch)
        onNodeWithTag("status_line").assertTextEquals("Update the app on both phones")
        ui = connected()
        onNodeWithTag("status_line").assertDoesNotExist()
    }

    @Test fun everyButtonSendsItsCommand() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        setContent { Box(portrait) { MainScreen(connected(), null, { sent += it }, {}) } }
        val expected = listOf(
            "btn_back10" to Command.SeekBy(-SEEK_STEP_MS),
            "btn_fwd10" to Command.SeekBy(SEEK_STEP_MS),
            "btn_playpause" to Command.TogglePlay,
            "btn_vol_down" to Command.VolumeStep(-1),
            "btn_vol_up" to Command.VolumeStep(1),
            "btn_bright_down" to Command.BrightnessStep(-1),
            "btn_bright_up" to Command.BrightnessStep(1),
            "btn_prev" to Command.Previous,
            "btn_next" to Command.Next,
            "btn_lock" to Command.SetLock(true),
            "btn_sleep" to Command.SetSleep(true),
            "top_area" to Command.SetCamera(true),
        )
        for ((tag, command) in expected) {
            sent.clear()
            onNodeWithTag(tag).performClick()
            assertEquals(listOf(command), sent, tag)
        }
    }

    @Test fun pressingWhenOnSendsTheOppositeCommand() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        setContent {
            Box(portrait) { MainScreen(connected(playing(locked = true, sleeping = true, cameraOn = true)), null, { sent += it }, {}) }
        }
        onNodeWithTag("btn_lock").performClick()
        onNodeWithTag("btn_sleep").performClick()
        onNodeWithTag("top_area").performClick()
        assertEquals(listOf(Command.SetLock(false), Command.SetSleep(false), Command.SetCamera(false)), sent)
    }

    @Test fun lockButtonReflectsStateOnly() = runComposeUiTest {
        var ui by mutableStateOf(connected(playing(locked = false, sleeping = false)))
        val sent = mutableListOf<Command>()
        setContent { Box(portrait) { MainScreen(ui, null, { sent += it }, {}) } }
        onNodeWithTag("btn_lock").assertContentDescriptionEquals("Lock off")
        onNodeWithTag("btn_lock").performClick()
        onNodeWithTag("btn_lock").assertContentDescriptionEquals("Lock off") // the press alone changes nothing
        assertEquals(listOf<Command>(Command.SetLock(true)), sent)
        ui = connected(playing(locked = true))
        onNodeWithTag("btn_lock").assertContentDescriptionEquals("Lock on")
        onNodeWithTag("btn_sleep").assertContentDescriptionEquals("Sleep off")
        ui = connected(playing(sleeping = true))
        onNodeWithTag("btn_sleep").assertContentDescriptionEquals("Sleep on")
    }

    @Test fun playPauseReflectsStateOnly() = runComposeUiTest {
        var ui by mutableStateOf(connected(playing(playing = false)))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("btn_playpause").assertContentDescriptionEquals("Play").performClick()
        onNodeWithTag("btn_playpause").assertContentDescriptionEquals("Play")
        ui = connected(playing(playing = true))
        onNodeWithTag("btn_playpause").assertContentDescriptionEquals("Pause")
    }

    @Test fun buttonsDisabledWhenNotConnected() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        var videos = 0
        for (status in listOf(ConnectionStatus.Searching, ConnectionStatus.NotConnected, ConnectionStatus.VersionMismatch)) {
            setContent { Box(portrait) { MainScreen(RemoteUiState(status), null, { sent += it }, { videos++ }) } }
            for (tag in ALL_MAIN_TAGS.filter { it.startsWith("btn_") }) {
                onNodeWithTag(tag).assertIsNotEnabled().performClick()
            }
            onNodeWithTag("top_area").performClick()
            onNodeWithTag("level_vol").assertTextContains("–", substring = true)
            onNodeWithTag("level_bright").assertTextContains("–", substring = true)
        }
        assertEquals(emptyList(), sent)
        assertEquals(0, videos)
    }

    @Test fun nothingLoadedDisablesOnlyPlaybackButtons() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(playing(videoId = null, title = null, positionMs = 0, durationMs = 0)), null, {}, {}) } }
        for (tag in listOf("btn_playpause", "btn_back10", "btn_fwd10", "btn_prev", "btn_next")) {
            onNodeWithTag(tag).assertIsNotEnabled()
        }
        for (tag in listOf("btn_vol_down", "btn_vol_up", "btn_bright_down", "btn_bright_up", "btn_lock", "btn_sleep", "btn_videos")) {
            onNodeWithTag(tag).assertIsEnabled()
        }
        onNodeWithTag("progress").assertTextContains("–", substring = true)
        onNodeWithText("Nothing playing").assertExists()
    }

    @Test fun videosButtonOpensVideos() = runComposeUiTest {
        var videos = 0
        setContent { Box(portrait) { MainScreen(connected(), null, {}, { videos++ }) } }
        onNodeWithTag("btn_videos").assertIsEnabled().performClick()
        assertEquals(1, videos)
    }

    @Test fun levelsAreShown() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(playing(volume = 7, volumeMax = 15, brightness = 6)), null, {}, {}) } }
        onNodeWithText("7 / 15").assertExists()
        onNodeWithText("6 / 10").assertExists()
    }

    @Test fun progressShowsElapsedAndTotal() = runComposeUiTest {
        var ui by mutableStateOf(connected(playing(positionMs = 65_000, durationMs = 760_000)))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("progress").assertTextContains("1:05 / 12:40", substring = true)
        ui = connected(playing(positionMs = 3_723_000, durationMs = 7_200_000))
        onNodeWithTag("progress").assertTextContains("1:02:03 / 2:00:00", substring = true)
    }

    @Test fun topAreaShowsTitleWithoutCamera() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(playing(title = "Farm animals 03")), null, {}, {}) } }
        onNodeWithText("Farm animals 03").assertExists()
    }

    @Test fun topAreaShowsCameraFrameInsteadOfTitle() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(playing(cameraOn = true)), pngBytes(), {}, {}) } }
        onNodeWithContentDescription("Camera").assertExists()
        onNodeWithText("Farm animals 03").assertDoesNotExist()
    }

    @Test fun brokenCameraFrameFallsBackToTitle() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(), byteArrayOf(1, 2, 3), {}, {}) } }
        onNodeWithText("Farm animals 03").assertExists()
    }

    private val iphoneSizes = listOf(
        Triple(393, 759, true), Triple(734, 372, false), Triple(375, 647, true), Triple(667, 375, false),
    )

    @Test fun everyControlLiesFullyInsideTheWindowAndNeverScrollsOnIphoneSizes() = runComposeUiTest {
        for ((w, h, portraitSize) in iphoneSizes) {
            for (status in listOf(null, ConnectionStatus.NotConnected)) {
                val ui = if (status == null) connected() else RemoteUiState(status)
                setContent { Box(Modifier.size(w.dp, h.dp).testTag("root")) { MainScreen(ui, null, {}, {}) } }
                val root = onNodeWithTag("root").getBoundsInRoot()
                val tags = ALL_MAIN_TAGS + listOfNotNull("status_line".takeIf { status != null })
                val heights = mutableListOf<Float>()
                for (tag in tags) {
                    val b = onNodeWithTag(tag).getBoundsInRoot()
                    val where = "$tag at ${w}x$h status=$status: $b in $root"
                    assertTrue(b.left >= root.left && b.top >= root.top && b.right <= root.right && b.bottom <= root.bottom, where)
                    if (tag.startsWith("btn_")) {
                        heights += b.height.value
                        // 88 dp where the window allows: portrait without a status line. Never below 72.
                        val floor = if (portraitSize && status == null) 88.dp else 72.dp
                        assertTrue(b.height >= floor, "$tag is ${b.height}, floor $floor ($where)")
                    }
                }
                val top = onNodeWithTag("top_area").getBoundsInRoot()
                assertTrue(top.height >= 56.dp, "top area ${top.height} at ${w}x$h")
            }
        }
    }

    @Test fun aVerticalSwipeStartingOnAButtonMovesNothing() = runComposeUiTest {
        for ((w, h, _) in iphoneSizes) {
            setContent { Box(Modifier.size(w.dp, h.dp)) { MainScreen(connected(), null, {}, {}) } }
            for (tag in listOf("btn_vol_up", "btn_prev", "btn_videos")) {
                val before = onNodeWithTag(tag).getBoundsInRoot()
                onNodeWithTag(tag).performTouchInput { swipeUp() }
                onNodeWithTag(tag).performTouchInput { swipeDown() }
                assertEquals(before, onNodeWithTag(tag).getBoundsInRoot(), "$tag moved at ${w}x$h")
            }
        }
    }

    @Test fun everyControlIsShownInADesktopWindowToo() = runComposeUiTest {
        for ((w, h) in listOf(390 to 844, 844 to 390)) {
            setContent { Box(Modifier.size(w.dp, h.dp)) { MainScreen(connected(), null, {}, {}) } }
            for (tag in ALL_MAIN_TAGS) onNodeWithTag(tag).assertIsDisplayed()
        }
    }

    @Test fun veryLongTitleStillShowsEveryControl() = runComposeUiTest {
        val title = "An extremely long title about animals on the farm and in the forest ".repeat(8)
        setContent { Box(portrait) { MainScreen(connected(playing(title = title)), null, {}, {}) } }
        for (tag in ALL_MAIN_TAGS) onNodeWithTag(tag).assertIsDisplayed()
    }

    @Test fun targetsAreAtLeast88dpInATallWindow() = runComposeUiTest {
        for ((w, h) in listOf(390 to 844)) {
            setContent { Box(Modifier.size(w.dp, h.dp)) { MainScreen(connected(), null, {}, {}) } }
            for (tag in ALL_MAIN_TAGS.filter { it.startsWith("btn_") }) onNodeWithTag(tag).assertHeightIsAtLeast(88.dp)
        }
    }
}
