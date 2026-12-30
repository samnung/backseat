package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The video on this phone, in the hands of a child: it may pause and jump, but only a long press closes it. */
@OptIn(ExperimentalTestApi::class)
class PhonePlayerScreenTest {
    private val a = phoneVideo("a.mp4", "Show")
    private val b = phoneVideo("b.mp4", "Show")
    private val c = phoneVideo("c.mp4", "Show")
    private val all = listOf(phoneVideo("alone.mp4"), a, b, phoneVideo("broken.avi", "Show", playable = false), c, phoneVideo("z.mp4", "Songs"))
    private val player = FakeVideoPlayer()
    private val positions = mutableMapOf<String, Long>()
    private var closes = 0
    private val paths get() = player.opened.map { it.first }

    private fun ComposeUiTest.show(first: app.backseat.remote.videos.PhoneVideo = b, w: Int = 844, h: Int = 390) = setContent {
        Box(Modifier.size(w.dp, h.dp)) { PhonePlayerScreen(all, first, player, positions, {}, { closes++ }) }
    }

    /** Somewhere no key ever is. */
    private fun ComposeUiTest.tap() = onNodeWithTag("phone_player").performTouchInput { down(center); up() }

    private fun ComposeUiTest.press(tag: String) {
        if (onNodeWithTag(tag).runCatching { fetchSemanticsNode() }.isFailure) tap()
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }

    @Test fun playsWithNothingOverThePicture() = runComposeUiTest {
        show()
        assertEquals(listOf(b.path to 0L), player.opened)
        for (tag in listOf("own_prev", "own_playpause", "own_next", "own_close")) onNodeWithTag(tag).assertDoesNotExist()
    }

    @Test fun aTapShowsTheKeysForAWhileAndDoesNothingElse() = runComposeUiTest {
        show()
        tap()
        onNodeWithTag("own_playpause").assertIsDisplayed()
        assertTrue(player.playing.value)
        mainClock.advanceTimeBy(6_000)
        onNodeWithTag("own_playpause").assertDoesNotExist()
        assertEquals(1, player.opened.size)
    }

    @Test fun pausesAndGoesOn() = runComposeUiTest {
        show()
        press("own_playpause")
        assertFalse(player.playing.value)
        press("own_playpause")
        assertTrue(player.playing.value)
        assertEquals(1, player.opened.size)
    }

    @Test fun jumpsWithinTheFolderPastWhatDoesNotPlay() = runComposeUiTest {
        show()
        press("own_next")
        assertEquals(listOf(b.path, c.path), paths)
        onNodeWithTag("own_next").assertIsNotEnabled()
        onNodeWithTag("own_prev").assertIsEnabled()
        press("own_prev"); press("own_prev")
        assertEquals(listOf(b.path, c.path, b.path, a.path), paths)
        onNodeWithTag("own_prev").assertIsNotEnabled()
        assertEquals(0, closes)
    }

    @Test fun aVideoLeftGoesOnWhereItWas() = runComposeUiTest {
        show()
        player.positionMs = 60_000
        press("own_next")
        player.positionMs = 5_000
        press("own_prev")
        assertEquals(listOf(b.path to 0L, c.path to 0L, b.path to 60_000L), player.opened)
    }

    @Test fun goesOnWithTheNextOneAndStopsAfterTheLast() = runComposeUiTest {
        show()
        player.positionMs = 754_000
        runOnIdle { player.ends() }
        waitForIdle()
        assertEquals(listOf(b.path, c.path), paths)
        runOnIdle { player.ends() }
        waitForIdle()
        assertEquals(0, closes)
        assertFalse(player.playing.value)
        press("own_playpause") // once more, from its beginning
        assertEquals(c.path to 0L, player.opened.last())
        assertTrue(positions.isEmpty(), "$positions")
    }

    @Test fun aTapOnTheCloseKeyDoesNotClose() = runComposeUiTest {
        show()
        repeat(5) { press("own_close") }
        assertEquals(0, closes)
        onNodeWithTag("own_close_hint").assertIsDisplayed()
    }

    @Test fun aLongPressCloses() = runComposeUiTest {
        show()
        player.positionMs = 60_000
        tap()
        waitForIdle()
        mainClock.autoAdvance = false // else it runs on by itself to the end of the ring
        onNodeWithTag("own_close").performTouchInput { down(center) }
        mainClock.advanceTimeBy(CLOSE_HOLD_MS - 300)
        assertEquals(0, closes)
        onNodeWithTag("own_close").assertIsDisplayed() // the keys stay while a finger is down
        mainClock.advanceTimeBy(600)
        assertEquals(1, closes)
        assertEquals(60_000L, positions[b.path])
    }

    @Test fun lettingGoOrSlidingOffStartsTheLongPressAgain() = runComposeUiTest {
        show()
        tap()
        waitForIdle()
        mainClock.autoAdvance = false // else it runs on by itself to the end of the ring
        onNodeWithTag("own_close").performTouchInput { down(center) }
        mainClock.advanceTimeBy(2_000)
        onNodeWithTag("own_close").performTouchInput { up() }
        mainClock.advanceTimeBy(100)
        onNodeWithTag("own_close").performTouchInput { down(center) }
        mainClock.advanceTimeBy(2_000)
        assertEquals(0, closes)
        onNodeWithTag("own_close").performTouchInput { moveTo(Offset(center.x + 400f, center.y)) }
        mainClock.advanceTimeBy(4_000)
        assertEquals(0, closes)
    }

    /** Small and apart, so a stray touch misses them; and what is touched is no larger than what is seen. */
    @Test fun theKeysAreSmallAndApartEitherWayUp() = runComposeUiTest {
        for ((w, h) in listOf(844 to 390, 390 to 844, 320 to 568)) {
            show(w = w, h = h)
            tap()
            val keys = listOf("own_prev", "own_playpause", "own_next", "own_close").map { onNodeWithTag(it).getUnclippedBoundsInRoot() }
            for (k in keys) {
                assertTrue(k.width <= 44.dp && k.height <= 44.dp, "$k")
                assertTrue(k.left >= 0.dp && k.top >= 0.dp && k.right <= w.dp && k.bottom <= h.dp, "$k")
            }
            assertTrue(keys[1].left - keys[0].right >= 24.dp && keys[2].left - keys[1].right >= 24.dp)
            assertTrue(keys[0].top > (h / 2).dp && keys[3].bottom < (h / 2).dp)
            mainClock.advanceTimeBy(6_000)
        }
    }

    @Test fun aTouchJustBesideAKeyMissesIt() = runComposeUiTest {
        show()
        tap()
        val key = onNodeWithTag("own_playpause").getUnclippedBoundsInRoot()
        onNodeWithTag("phone_player").performTouchInput {
            down(Offset((key.left - 3.dp).toPx(), ((key.top + key.bottom) / 2).toPx())); up()
        }
        waitForIdle()
        assertTrue(player.playing.value)
    }

    @Test fun leavingTheScreenClosesThePlayer() = runComposeUiTest {
        show()
        setContent { }
        waitForIdle()
        assertEquals(1, player.closed)
    }
}
