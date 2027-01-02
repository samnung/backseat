package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.down
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import app.backseat.protocol.Command
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class VideosScreenTest {
    private val size = Modifier.size(390.dp, 844.dp)
    private val lib = library("Animals" to listOf(video("a", "Farm animals 03"), video("b", positionMs = 5_000)), "Songs" to listOf(video("c")))

    @Test fun rowTapPlaysVideo() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        var back = 0
        setContent { Box(size) { VideosScreen(connected(library = lib), { null }, { sent += it }, { back++ }) } }
        onNodeWithTag("video_row_a").performClick()
        assertEquals(listOf<Command>(Command.PlayVideo("a")), sent)
        assertEquals(1, back)
    }

    @Test fun unplayableRowIsDisabled() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        var back = 0
        val l = library("Animals" to listOf(video("a"), video("x", playable = false)))
        setContent { Box(size) { VideosScreen(connected(library = l), { null }, { sent += it }, { back++ }) } }
        onNodeWithTag("video_row_a").assertIsEnabled()
        onNodeWithTag("video_row_x").assertIsNotEnabled().performClick()
        assertEquals(emptyList(), sent)
        assertEquals(0, back)
    }

    @Test fun emptyLibraryShowsMessage() = runComposeUiTest {
        setContent { Box(size) { VideosScreen(connected(library = library()), { null }, {}, {}) } }
        onNodeWithTag("empty_library").assertTextEquals("No videos on the child's phone yet.")
    }

    @Test fun noLibraryYetShowsAMessageNotAnEmptyList() = runComposeUiTest {
        var ui by mutableStateOf(connected(library = null))
        setContent { Box(size) { VideosScreen(ui, { null }, {}, {}) } }
        onNodeWithTag("library_loading").assertTextEquals("Getting the videos from the child's phone…")
        onNodeWithTag("empty_library").assertDoesNotExist()
        ui = connected(library = lib)
        onNodeWithTag("library_loading").assertDoesNotExist()
        onNodeWithTag("video_row_a").assertExists()
    }

    @Test fun sectionsWithoutVideosCountAsEmpty() = runComposeUiTest {
        setContent { Box(size) { VideosScreen(connected(library = library("Animals" to emptyList())), { null }, {}, {}) } }
        onNodeWithTag("empty_library").assertExists()
    }

    @Test fun sectionHeadersAreShown() = runComposeUiTest {
        setContent { Box(size) { VideosScreen(connected(library = lib), { null }, {}, {}) } }
        onNodeWithText("Animals").assertExists()
        onNodeWithText("Songs").assertExists()
        onNodeWithTag("empty_library").assertDoesNotExist()
    }

    @Test fun videosOfNoFolderHaveNoEmptyHeader() = runComposeUiTest {
        val l = library("" to listOf(video("r")), "Animals" to listOf(video("a")))
        setContent { Box(size) { VideosScreen(connected(library = l), { null }, {}, {}) } }
        onNodeWithTag("video_row_r").assertExists()
        onNodeWithText("Animals").assertExists()
        onNodeWithText("").assertDoesNotExist()
    }

    @Test fun partlyWatchedOnlyWhenPositionIsAboveZero() = runComposeUiTest {
        setContent { Box(size) { VideosScreen(connected(library = lib), { null }, {}, {}) } }
        onNodeWithTag("video_row_b").assertTextContains("partly watched", substring = true)
        onNodeWithTag("video_row_a").assert(!hasText("partly watched", substring = true))
        onNodeWithTag("video_row_c").assert(!hasText("partly watched", substring = true))
    }

    @Test fun rowsAreBigAndLongTitlesFit() = runComposeUiTest {
        val long = "A very long title about animals on the farm and in the forest ".repeat(6)
        val l = library("Animals" to listOf(video("a", long)))
        setContent { Box(size) { VideosScreen(connected(library = l), { null }, {}, {}) } }
        onNodeWithTag("video_row_a").assertHeightIsAtLeast(72.dp).assertIsDisplayed()
    }

    @Test fun thumbnailShownWhenFetchedAndPlaceholderOtherwise() = runComposeUiTest {
        val png = pngBytes()
        val l = library("Animals" to listOf(video("a"), video("b"), video("c")))
        val thumb: suspend (String) -> ByteArray? = { id ->
            when (id) { "a" -> png; "b" -> byteArrayOf(1, 2, 3); else -> null }
        }
        setContent { Box(size) { VideosScreen(connected(library = l), thumb, {}, {}) } }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("thumb_image_a", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("thumb_image_a", useUnmergedTree = true).assertExists()
        for (id in listOf("b", "c")) {
            onNodeWithTag("thumb_placeholder_$id", useUnmergedTree = true).assertExists()
            onNodeWithTag("thumb_image_$id", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun seekBarOnlyWhenAVideoIsLoaded() = runComposeUiTest {
        setContent { Box(size) { VideosScreen(connected(playing(videoId = null, title = null), lib), { null }, {}, {}) } }
        onNodeWithTag("seek_bar").assertDoesNotExist()
    }

    @Test fun seekBarSendsSeekToOnRelease() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        val ui = connected(playing(positionMs = 10_000, durationMs = 100_000), lib)
        setContent { Box(size) { VideosScreen(ui, { null }, { sent += it }, {}) } }
        onNodeWithTag("seek_bar").performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.5f, centerY))
        }
        assertEquals(emptyList(), sent, "nothing is sent while dragging")
        onNodeWithTag("seek_bar").performTouchInput { up() }
        assertEquals(1, sent.size)
        val seek = sent.single() as Command.SeekTo
        assertTrue(seek.positionMs in 48_000..52_000, "released near the middle: ${seek.positionMs}")
    }

    @Test fun seekBarShowsDraggedPositionWhileDragging() = runComposeUiTest {
        val ui = connected(playing(positionMs = 10_000, durationMs = 100_000), lib)
        setContent { Box(size) { VideosScreen(ui, { null }, {}, {}) } }
        onNodeWithText("0:10 / 1:40").assertExists()
        onNodeWithTag("seek_bar").performTouchInput { down(Offset(width * 0.5f, centerY)) }
        onNodeWithText("0:50 / 1:40").assertExists()
        onNodeWithTag("seek_bar").performTouchInput { up() }
        onNodeWithText("0:10 / 1:40").assertExists() // back to what the Android reports
    }

    @Test fun duplicateIdsAndSectionNamesDoNotCrashAndEveryRowWorks() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        val l = library(
            "Animals" to listOf(video("a", "First a"), video("a", "Second a")),
            "Animals" to listOf(video("a", "Third a")),
        )
        setContent { Box(size) { VideosScreen(connected(library = l), { null }, { sent += it }, {}) } }
        val rows = onAllNodesWithTag("video_row_a")
        assertEquals(3, rows.fetchSemanticsNodes().size)
        for (i in 0..2) rows[i].performClick()
        assertEquals<List<Command>>(List(3) { Command.PlayVideo("a") }, sent)
    }

    @Test fun theCurrentVideoIsMarkedPlayingAndNoOtherIs() = runComposeUiTest {
        var ui by mutableStateOf(connected(playing(videoId = "a"), lib))
        setContent { Box(size) { VideosScreen(ui, { null }, {}, {}) } }
        onNodeWithTag("mark_playing_a", useUnmergedTree = true).assertExists()
        onNodeWithTag("video_row_a").assertTextContains("Playing", substring = true)
        onNodeWithTag("mark_playing_b", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("mark_playing_c", useUnmergedTree = true).assertDoesNotExist()
        ui = connected(playing(videoId = "b"), lib)
        onNodeWithTag("mark_playing_a", useUnmergedTree = true).assertDoesNotExist()
        // The current one shows Playing rather than how far it was watched.
        onNodeWithTag("mark_playing_b", useUnmergedTree = true).assertExists()
        onNodeWithTag("mark_partly_b", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun partlyWatchedIsASmallBar() = runComposeUiTest {
        setContent { Box(size) { VideosScreen(connected(library = lib), { null }, {}, {}) } }
        onNodeWithTag("mark_partly_b", useUnmergedTree = true).assertExists()
        onNodeWithTag("mark_partly_a", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("mark_partly_c", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun rowsShowTheLengthAndUnplayableOnesSaySo() = runComposeUiTest {
        val l = library("Animals" to listOf(video("a"), video("x", positionMs = 5_000, playable = false)))
        setContent { Box(size) { VideosScreen(connected(playing(videoId = "x"), l), { null }, {}, {}) } }
        onNodeWithTag("video_row_a").assertTextContains("5:00", substring = true)
        onNodeWithTag("video_row_x").assertTextContains("Can’t play this file", substring = true)
        // No mark on a file that cannot play, even the current or a partly watched one.
        onNodeWithTag("mark_playing_x", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("mark_partly_x", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun backButtonGoesBackAndRowTapUsesOnBack() = runComposeUiTest {
        var back = 0
        var button = 0
        setContent { Box(size) { VideosScreen(connected(library = lib), { null }, {}, { back++ }, { button++ }) } }
        onNodeWithTag("btn_back").performClick()
        assertEquals(0 to 1, back to button)
        onNodeWithTag("video_row_a").performClick()
        assertEquals(1 to 1, back to button)
    }
}
