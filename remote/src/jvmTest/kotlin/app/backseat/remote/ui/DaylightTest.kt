package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import app.backseat.protocol.Command
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.RemoteUiState
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The restyle ("Daylight"): theme, keys, the Camera chip and the not-connected message. */
@OptIn(ExperimentalTestApi::class)
class DaylightTest {
    private val portrait = Modifier.size(393.dp, 759.dp)

    private fun ImageBitmap.colorAt(fx: Float, fy: Float): Color {
        val x = (width * fx).toInt().coerceIn(0, width - 1)
        val y = (height * fy).toInt().coerceIn(0, height - 1)
        return toPixelMap()[x, y]
    }

    private fun assertColor(expected: Color, actual: Color, what: String) {
        val close = abs(expected.red - actual.red) < 0.02f && abs(expected.green - actual.green) < 0.02f &&
            abs(expected.blue - actual.blue) < 0.02f
        assertTrue(close, "$what: expected $expected, got $actual")
    }

    /** The face of a key, away from its corners, its edge and what is drawn on it. */
    private fun ComposeUiTest.face(tag: String) = onNodeWithTag(tag).captureToImage().colorAt(0.08f, 0.3f)

    /** The solid lower edge of a key. */
    private fun ComposeUiTest.edge(tag: String): Color {
        val image = onNodeWithTag(tag).captureToImage()
        return image.colorAt(0.5f, (image.height - 2f) / image.height)
    }

    @Test fun theThemePicksTheColourSetForTheSystemSetting() {
        assertEquals(LightColors, backseatColors(dark = false))
        assertEquals(DarkColors, backseatColors(dark = true))
        assertEquals(Color(0xFFF7F3E8), LightColors.ground)
        assertEquals(Color(0xFF14171C), DarkColors.ground)
    }

    @Test fun eachThemePaintsItsOwnGroundAndKeys() = runComposeUiTest {
        for (dark in listOf(false, true)) {
            val c = backseatColors(dark)
            setContent { Box(portrait.testTag("root")) { BackseatTheme(dark) { MainScreen(connected(), null, {}, {}) } } }
            assertColor(c.ground, onNodeWithTag("root").captureToImage().colorAt(0.005f, 0.5f), "ground, dark=$dark")
            assertColor(c.key, face("btn_back10"), "key, dark=$dark")
            assertColor(c.edge, edge("btn_back10"), "key edge, dark=$dark")
            assertColor(c.key, face("btn_vol_up"), "key on a card, dark=$dark")
            assertColor(c.edge2, edge("btn_vol_up"), "edge of a key on a card, dark=$dark")
        }
    }

    @Test fun aKeyThatIsOnUsesTheInverseFill() = runComposeUiTest {
        var ui by mutableStateOf(connected(playing(locked = false, sleeping = false)))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        assertColor(LightColors.key, face("btn_lock"), "Lock off")
        onNodeWithTag("btn_lock").assert(hasText("Lock"))
        ui = connected(playing(locked = true))
        assertColor(LightColors.onBg, face("btn_lock"), "Lock on")
        assertColor(LightColors.onEdge, edge("btn_lock"), "Lock on, edge")
        onNodeWithTag("btn_lock").assert(hasText("Locked"))
        assertColor(LightColors.key, face("btn_sleep"), "Sleep off")
        onNodeWithTag("btn_sleep").assert(hasText("Sleep"))
        ui = connected(playing(locked = true, sleeping = true))
        assertColor(LightColors.onBg, face("btn_sleep"), "Sleep on")
        onNodeWithTag("btn_sleep").assert(hasText("Sleeping"))
        // Lock is off while sleeping: dimmed, still saying what is restored.
        assertColor(LightColors.offKey, face("btn_lock"), "Lock while sleeping")
        onNodeWithTag("btn_lock").assert(hasText("Locked"))
    }

    @Test fun playPauseIsAmberAndDisabledKeysAreDimmed() = runComposeUiTest {
        var ui by mutableStateOf(connected())
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        assertColor(Amber, face("btn_playpause"), "play")
        assertColor(LightColors.playEdge, edge("btn_playpause"), "play, edge")
        ui = RemoteUiState(ConnectionStatus.NotConnected)
        assertColor(LightColors.offPlay, face("btn_playpause"), "play, disabled")
        assertColor(LightColors.offKey, face("btn_back10"), "a disabled key")
        assertColor(LightColors.offEdge, edge("btn_back10"), "a disabled key, edge")
    }

    @Test fun aPressedKeySinksOntoItsEdge() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(), null, {}, {}) } }
        fun top() = onNodeWithTag("btn_videos").captureToImage().let { it.colorAt(0.5f, 1.5f / it.height) }
        assertColor(LightColors.key, top(), "the face's top, at rest")
        onNodeWithTag("btn_videos").performTouchInput { down(center) }
        mainClock.advanceTimeBy(200)
        assertColor(LightColors.ground, top(), "the face's top while pressed: it has sunk")
        onNodeWithTag("btn_videos").performTouchInput { up() }
        mainClock.advanceTimeBy(200)
        assertColor(LightColors.key, top(), "the face's top, released")
    }

    @Test fun theCameraChipTurnsTheCameraOnAndOffAndShowsOnlyWhatThePlayerReports() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        var ui by mutableStateOf(connected(playing(cameraOn = false)))
        setContent { Box(portrait) { MainScreen(ui, null, { sent += it }, {}) } }
        // Colours first: after a click the pointer stays over the picture area, whose hover shade covers it.
        assertColor(LightColors.chipBg, onNodeWithTag("btn_camera").captureToImage().colorAt(0.5f, 0.1f), "chip, camera off")
        ui = connected(playing(cameraOn = true))
        assertColor(LightColors.onBg, onNodeWithTag("btn_camera").captureToImage().colorAt(0.5f, 0.1f), "chip, camera on (the inverse fill)")
        ui = connected(playing(cameraOn = false))
        onNodeWithTag("btn_camera").assertContentDescriptionEquals("Camera off").performClick()
        assertEquals(listOf<Command>(Command.SetCamera(true)), sent)
        onNodeWithTag("btn_camera").assertContentDescriptionEquals("Camera off") // the press alone changes nothing
        ui = connected(playing(cameraOn = true))
        onNodeWithTag("btn_camera").assertContentDescriptionEquals("Camera on")
        sent.clear()
        onNodeWithTag("btn_camera").performClick()
        assertEquals(listOf<Command>(Command.SetCamera(false)), sent)
    }

    @Test fun theCameraChipSitsInThePictureAndStaysOverTheCameraPicture() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        setContent { Box(portrait) { MainScreen(connected(playing(cameraOn = true)), jpegBytes(), { sent += it }, {}) } }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("camera_view", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val top = onNodeWithTag("top_area").getBoundsInRoot()
        val chip = onNodeWithTag("btn_camera").getBoundsInRoot()
        assertTrue(chip.left >= top.left && chip.right <= top.right && chip.top >= top.top && chip.bottom <= top.bottom, "chip $chip outside $top")
        assertTrue(chip.height >= 44.dp, "chip ${chip.height}")
        onNodeWithTag("btn_camera").performClick()
        assertEquals(listOf<Command>(Command.SetCamera(false)), sent)
    }

    @Test fun notConnectedShowsTheMessageInsteadOfAPictureAndNoChip() = runComposeUiTest {
        var ui by mutableStateOf(RemoteUiState(ConnectionStatus.Searching))
        val t = Thumbs({ jpegBytes() })
        setContent { Box(portrait) { MainScreen(ui, jpegBytes(), {}, {}, t) } }
        for (status in listOf(ConnectionStatus.Searching, ConnectionStatus.NotConnected, ConnectionStatus.VersionMismatch)) {
            ui = RemoteUiState(status)
            waitForIdle()
            onNodeWithTag("status_message").assertExists()
            onNodeWithTag("btn_camera").assertDoesNotExist()
            assertTrue(onAllNodesWithTag("top_thumb", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithTag("camera_view", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            assertColor(LightColors.card, onNodeWithTag("top_area").captureToImage().colorAt(0.03f, 0.5f), "the message's ground for $status")
        }
        ui = connected()
        onNodeWithTag("status_message").assertDoesNotExist()
        onNodeWithTag("btn_camera").assertExists()
        t.close()
    }
}
