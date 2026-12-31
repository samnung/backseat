package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.backseat.remote.CodeNote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class CodeEntryTest {
    private val size = Modifier.size(390.dp, 700.dp)

    private fun ComposeUiTest.tap(digits: String) {
        for (d in digits) onNodeWithTag("key_$d").performClick()
    }

    private fun ComposeUiTest.places(text: String) =
        onNodeWithTag("code_places").assertContentDescriptionEquals(text)

    @Test fun sixDigitsSubmitOnce() = runComposeUiTest {
        val codes = mutableListOf<String>()
        setContent { Box(size) { CodeEntry(null, busy = false, onCode = { codes += it }) } }
        tap("00012")
        assertEquals(emptyList(), codes)
        tap("3")
        assertEquals(listOf("000123"), codes)
    }

    @Test fun deleteTakesTheLastDigit() = runComposeUiTest {
        val codes = mutableListOf<String>()
        setContent { Box(size) { CodeEntry(null, busy = false, onCode = { codes += it }) } }
        places("Code, 0 of 6 digits entered")
        tap("48")
        places("Code, 2 of 6 digits entered: 4 8")
        onNodeWithTag("key_delete").assertContentDescriptionEquals("Delete").performClick()
        places("Code, 1 of 6 digits entered: 4")
        tap("12345")
        assertEquals(listOf("412345"), codes)
    }

    @Test fun aSeventhDigitDoesNothing() = runComposeUiTest {
        val codes = mutableListOf<String>()
        setContent { Box(size) { CodeEntry(null, busy = false, onCode = { codes += it }) } }
        tap("1234567")
        assertEquals(listOf("123456"), codes)
        places("Code, 6 of 6 digits entered: 1 2 3 4 5 6")
    }

    @Test fun keysDoNothingWhileBusy() = runComposeUiTest {
        val codes = mutableListOf<String>()
        var busy by mutableStateOf(false)
        setContent { Box(size) { CodeEntry(null, busy, onCode = { codes += it }) } }
        tap("123")
        busy = true
        waitForIdle()
        onNodeWithTag("code_headline").assertTextEquals("Pairing…")
        tap("4567")
        onNodeWithTag("key_delete").performClick()
        places("Code, 3 of 6 digits entered: 1 2 3") // digits and delete alike leave it as it was
        assertEquals(emptyList(), codes)
        // With six in, too: the sixth digit already went.
        busy = false
        waitForIdle()
        tap("123456")
        busy = true
        waitForIdle()
        tap("7")
        onNodeWithTag("key_delete").performClick()
        places("Code, 6 of 6 digits entered: 1 2 3 4 5 6")
        assertEquals(listOf("123456"), codes)
    }

    @Test fun theNoteShowsItsTexts() = runComposeUiTest {
        var note by mutableStateOf<CodeNote?>(null)
        setContent { Box(size) { CodeEntry(note, busy = false, onCode = {}) } }
        onNodeWithTag("code_note_headline", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("code_headline").assertTextEquals("Enter the code shown on the player")
        note = CodeNote.NoMatch
        onNodeWithTag("code_note_headline", useUnmergedTree = true).assertTextEquals("That code did not match.")
        onNodeWithTag("code_note_detail", useUnmergedTree = true).assertTextEquals("Enter the code the player shows now.")
        note = CodeNote.NotFinished
        onNodeWithTag("code_note_headline", useUnmergedTree = true).assertTextEquals("Pairing did not finish.")
        onNodeWithTag("code_note_detail", useUnmergedTree = true).assertTextEquals("Enter the code the player shows now.")
        note = null
        onNodeWithTag("code_note_headline", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun theEntryIsEmptyAgainAfterAFailedTry() = runComposeUiTest {
        var busy by mutableStateOf(false)
        var note by mutableStateOf<CodeNote?>(null)
        setContent { Box(size) { CodeEntry(note, busy, onCode = {}) } }
        tap("123456")
        busy = true
        waitForIdle()
        places("Code, 6 of 6 digits entered: 1 2 3 4 5 6")
        busy = false
        note = CodeNote.NoMatch
        waitForIdle()
        places("Code, 0 of 6 digits entered")
        tap("9")
        places("Code, 1 of 6 digits entered: 9")
    }

    @Test fun everyKeyIsAtLeastTheMinimumTouchTarget() = runComposeUiTest {
        setContent { Box(size) { CodeEntry(null, busy = false, onCode = {}) } }
        for (key in "0123456789".map { "key_$it" } + "key_delete") {
            onNodeWithTag(key).assertHeightIsAtLeast(BUTTON_MIN_HEIGHT).assertWidthIsAtLeast(BUTTON_MIN_HEIGHT)
        }
    }

    /** On a tall phone the pad is under the middle; on a small one it starts higher, but nothing is cut off. */
    @Test fun thePadIsInTheLowerHalfAndEveryKeyIsInside() = runComposeUiTest {
        for ((w, h) in listOf(390 to 700, 320 to 560, 700 to 330)) {
            setContent { Box(Modifier.size(w.dp, h.dp).testTag("root")) { CodeEntry(CodeNote.NoMatch, busy = false, onCode = {}) } }
            val root = onNodeWithTag("root").getBoundsInRoot()
            for (key in "0123456789".map { "key_$it" } + "key_delete") {
                val b = onNodeWithTag(key).getBoundsInRoot()
                assertTrue(b.left >= root.left && b.right <= root.right && b.bottom <= root.bottom && b.top >= root.top, "$key $b outside $root at ${w}x$h")
                if (h == 700) assertTrue((b.top + b.bottom) / 2 >= root.top + (h / 2f).dp, "$key $b not in the lower half at ${w}x$h")
            }
        }
    }

    @Test fun keysKeepTheirSizeAtALargeFontScale() = runComposeUiTest {
        var scale by mutableStateOf(1f)
        setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { Box(size) { CodeEntry(null, busy = false, onCode = {}) } }
        }
        val normal = onNodeWithTag("key_5").getBoundsInRoot()
        scale = 2f
        waitForIdle()
        val big = onNodeWithTag("key_5").getBoundsInRoot()
        assertEquals(normal.width, big.width)
        assertEquals(normal.height, big.height)
    }
}
