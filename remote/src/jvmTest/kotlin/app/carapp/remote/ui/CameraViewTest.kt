package app.carapp.remote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CameraViewTest {
    private val red = jpegBytes(argb = 0xFFFF0000.toInt())
    private val blue = jpegBytes(argb = 0xFF0000FF.toInt())

    private fun ComposeUiTest.pictureShown() =
        onAllNodesWithTag("camera_view", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.waitForPicture() = waitUntil(timeoutMillis = 5_000) { pictureShown() }

    private enum class Px { Black, Red, Blue, Other }

    private fun ImageBitmap.at(fx: Float, fy: Float): Px {
        val c = toPixelMap()[(width * fx).toInt().coerceIn(0, width - 1), (height * fy).toInt().coerceIn(0, height - 1)]
        return when {
            c.red < 0.1f && c.green < 0.1f && c.blue < 0.1f -> Px.Black
            c.red > 0.8f && c.green < 0.25f && c.blue < 0.25f -> Px.Red
            c.blue > 0.8f && c.red < 0.25f && c.green < 0.25f -> Px.Blue
            else -> Px.Other
        }
    }

    @Test fun undecodableFrameDoesNotCrash() = runComposeUiTest {
        val decodes = AtomicInteger()
        setContent {
            Box(Modifier.size(300.dp, 200.dp)) {
                CameraView(byteArrayOf(1, 2, 3), placeholder = { Label("Farm animals 03") }, decode = { decodes.incrementAndGet(); decodeFrame(it) })
            }
        }
        waitUntil(timeoutMillis = 5_000) { decodes.get() == 1 }
        waitForIdle()
        // Nothing to show yet: the title stays, as before the first picture.
        assertTrue(!pictureShown())
        onNodeWithText("Farm animals 03").assertExists()
    }

    @Test fun thePublicViewShowsAPicture() = runComposeUiTest {
        setContent { Box(Modifier.size(300.dp, 200.dp)) { CameraView(jpegBytes(2, 2)) } }
        waitForPicture()
    }

    @Test fun pictureKeepsItsShapeCentredOnBlackInAWideArea() = runComposeUiTest {
        setContent { Box(Modifier.size(400.dp, 200.dp).testTag("area")) { CameraView(red) } }
        waitForPicture()
        val image = onNodeWithTag("area").captureToImage()
        // 4:3 in 400x200: 267 wide, full height, centred; black either side.
        assertEquals(Px.Black, image.at(0.05f, 0.5f))
        assertEquals(Px.Red, image.at(0.2f, 0.5f))
        assertEquals(Px.Red, image.at(0.5f, 0.02f))
        assertEquals(Px.Red, image.at(0.5f, 0.98f))
        assertEquals(Px.Red, image.at(0.8f, 0.5f))
        assertEquals(Px.Black, image.at(0.95f, 0.5f))
    }

    @Test fun pictureKeepsItsShapeCentredOnBlackInATallArea() = runComposeUiTest {
        setContent { Box(Modifier.size(200.dp, 400.dp).testTag("area")) { CameraView(red) } }
        waitForPicture()
        val image = onNodeWithTag("area").captureToImage()
        // 4:3 in 200x400: full width, 150 high, centred; black above and below.
        assertEquals(Px.Black, image.at(0.5f, 0.05f))
        assertEquals(Px.Red, image.at(0.5f, 0.35f))
        assertEquals(Px.Red, image.at(0.02f, 0.5f))
        assertEquals(Px.Red, image.at(0.98f, 0.5f))
        assertEquals(Px.Red, image.at(0.5f, 0.65f))
        assertEquals(Px.Black, image.at(0.5f, 0.95f))
    }

    @Test fun aNewFrameReplacesThePicture() = runComposeUiTest {
        var frame by mutableStateOf(red)
        setContent { Box(Modifier.size(400.dp, 300.dp).testTag("area")) { CameraView(frame) } }
        waitForPicture()
        assertEquals(Px.Red, onNodeWithTag("area").captureToImage().at(0.5f, 0.5f))
        frame = blue
        waitUntil(timeoutMillis = 5_000) { onNodeWithTag("area").captureToImage().at(0.5f, 0.5f) == Px.Blue }
    }

    @Test fun aBrokenFrameIsSkippedAndTheLastGoodPictureStays() = runComposeUiTest {
        val decodes = AtomicInteger()
        var frame by mutableStateOf(red)
        setContent {
            Box(Modifier.size(400.dp, 300.dp).testTag("area")) {
                CameraView(frame, decode = { decodes.incrementAndGet(); decodeFrame(it) })
            }
        }
        waitForPicture()
        frame = byteArrayOf(1, 2, 3)
        waitUntil(timeoutMillis = 5_000) { decodes.get() == 2 }
        waitForIdle()
        assertTrue(pictureShown())
        assertEquals(Px.Red, onNodeWithTag("area").captureToImage().at(0.5f, 0.5f))
        frame = blue // and the next good one shows
        waitUntil(timeoutMillis = 5_000) { onNodeWithTag("area").captureToImage().at(0.5f, 0.5f) == Px.Blue }
    }

    @Test fun framesArrivingFasterThanTheyDecodeAreSkippedNotQueued() = runComposeUiTest {
        val decoded = Collections.synchronizedList(mutableListOf<Int>())
        val running = AtomicInteger()
        val most = AtomicInteger()
        val frames = List(20) { jpegBytes(4, 4, argb = if (it == 19) 0xFF0000FF.toInt() else 0xFFFF0000.toInt()) }
        var frame by mutableStateOf(frames[0])
        setContent {
            Box(Modifier.size(400.dp, 300.dp).testTag("area")) {
                CameraView(frame, decode = { bytes ->
                    most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    Thread.sleep(300)
                    running.decrementAndGet()
                    decoded += frames.indexOfFirst { it === bytes }
                    decodeFrame(bytes)
                })
            }
        }
        for (f in frames.drop(1)) {
            frame = f
            waitForIdle()
            Thread.sleep(20)
        }
        waitUntil(timeoutMillis = 5_000) { decoded.lastOrNull() == 19 }
        waitUntil(timeoutMillis = 5_000) { onNodeWithTag("area").captureToImage().at(0.5f, 0.5f) == Px.Blue }
        assertEquals(1, most.get(), "one decode at a time")
        assertTrue(decoded.size < frames.size, "decoded $decoded: frames that were overtaken are skipped")
        assertEquals(decoded.sorted(), decoded, "never an older frame after a newer one")
    }

    @Test fun decodingRunsOffTheMainThreadAndNeverHoldsUpATap() = runComposeUiTest {
        var uiThread: Thread? = null
        var decodeThread: Thread? = null
        val decodeStarted = AtomicInteger()
        var taps = 0
        setContent {
            SideEffect { uiThread = Thread.currentThread() }
            Column {
                Box(Modifier.size(300.dp, 200.dp)) {
                    CameraView(red, decode = {
                        decodeThread = Thread.currentThread()
                        decodeStarted.incrementAndGet()
                        Thread.sleep(3_000) // a very slow decode
                        decodeFrame(it)
                    })
                }
                Box(Modifier.size(88.dp).testTag("button").clickable { taps++ })
            }
        }
        waitUntil(timeoutMillis = 5_000) { decodeStarted.get() == 1 }
        val before = System.nanoTime()
        onNodeWithTag("button").performClick()
        val tookMs = (System.nanoTime() - before) / 1_000_000
        assertEquals(1, taps)
        assertTrue(tookMs < 1_500, "the tap took $tookMs ms while a 3 s decode was running")
        assertNotEquals(uiThread, decodeThread)
        waitForPicture()
    }
}
