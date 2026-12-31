package app.backseat.remote.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasShow
import app.backseat.protocol.NasStatus
import app.backseat.protocol.NasWait
import app.backseat.remote.nas.NasUi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class NasScreenTest {
    private val shows = listOf(NasShow("Bluey", 3, 3_000_000_000, 3_000_000_000), NasShow("Krtek", 2, 1_000_000_000, 1_000_000_000))
    private val signedIn = NasStatus("a", "s", "TV", shows, roomBytes = 9_000_000_000)

    /** A parent ticks several shows one after another: none may move away from under the finger. */
    @Test fun theRowsStayWhereTheyAreWhenOneIsTicked() = runComposeUiTest {
        var status by mutableStateOf(signedIn)
        setContent { BackseatTheme(false) { NasScreen(NasUi(status), NoNasActions) {} } }
        val before = onNodeWithTag("nas_show_Krtek").getUnclippedBoundsInRoot()
        val ticked = signedIn.copy(shows = listOf(shows[0].copy(wanted = true), shows[1]))
        for (next in listOf(ticked, ticked.copy(fetching = "Bluey", file = "A quite long name of an episode, the one with the balloon.mp4", fetchedBytes = 1, fetchingBytes = 2), ticked.copy(wait = NasWait.Battery), ticked.copy(looking = true), ticked.copy(problem = NasProblem.NotFound))) {
            status = next
            waitForIdle()
            assertEquals(before, onNodeWithTag("nas_show_Krtek").getUnclippedBoundsInRoot(), "$next")
        }
    }

    @Test fun whatWasNotLookedAtIsNotCalledDoneOrEmpty() = runComposeUiTest {
        var status by mutableStateOf(signedIn.copy(shows = emptyList(), wait = NasWait.NoWifi))
        setContent { BackseatTheme(false) { NasScreen(NasUi(status), NoNasActions) {} } }
        onNodeWithTag("nas_line").assertTextEquals("Downloading waits")
        status = signedIn.copy(shows = listOf(NasShow("Bluey", wanted = true)), wait = NasWait.NoWifi)
        waitForIdle()
        onNodeWithTag("nas_line").assertTextEquals("Downloading waits")
    }

    @Test fun oneBarIsForTheWholeImportAndOneForTheFile() = runComposeUiTest {
        val half = shows[0].copy(wanted = true, leftBytes = 2_000_000_000, have = 1)
        var status by mutableStateOf(signedIn.copy(shows = listOf(half, shows[1].copy(wanted = true)), fetching = "Bluey", file = "02 Camping.mp4", fetchedBytes = 500_000_000, fetchingBytes = 1_000_000_000))
        setContent { BackseatTheme(false) { NasScreen(NasUi(status), NoNasActions) {} } }
        fun bar(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        assertEquals(0.375f, bar("nas_whole")) // 1.5 of the 4 GB of both shows
        onNodeWithTag("nas_percent").assertTextEquals("37\u00a0%")
        onNodeWithTag("nas_file").assertTextEquals("02 Camping.mp4")
        assertEquals(0.5f, bar("nas_file_bar"))
        status = status.copy(fetching = null, wait = NasWait.Busy)
        waitForIdle()
        assertEquals(0.375f, bar("nas_whole")) // waiting takes nothing away
        onNodeWithTag("nas_file").assertDoesNotExist()
    }

    @Test fun theWholeIsCountedOnlyWhereItIsKnown() {
        assertNull(nasProgress(signedIn)) // nothing ticked
        assertNull(nasProgress(signedIn.copy(shows = listOf(shows[0].copy(wanted = true), NasShow("Krtek", wanted = true)))))
        assertEquals(1f, nasProgress(signedIn.copy(shows = listOf(shows[0].copy(wanted = true, leftBytes = 0)))))
        assertEquals(1f, nasProgress(signedIn.copy(shows = listOf(shows[0].copy(wanted = true, leftBytes = 5)), fetchedBytes = 99)))
    }

    @Test fun anOpenNasNeedsNoUserAndNoPassword() = runComposeUiTest {
        val sent = mutableListOf<String>()
        val actions = object : NasActions by NoNasActions {
            override fun signIn(address: String, share: String, user: String, password: String) { sent += "$address|$share|$user|$password" }
        }
        var ui by mutableStateOf(NasUi(NasStatus(), places = emptyList()))
        setContent { BackseatTheme(false) { NasScreen(ui, actions) {} } }
        onNodeWithTag("nas_address").performTextInput("10.0.0.2")
        onNodeWithTag("nas_sign_in").assertIsNotEnabled()
        onNodeWithTag("nas_share").performTextInput("video")
        onNodeWithTag("nas_sign_in").assertIsEnabled().performClick()
        assertEquals(listOf("10.0.0.2|video||"), sent)
        ui = ui.copy(problem = NasProblem.Refused)
        waitForIdle()
        onNodeWithTag("nas_problem").assertTextEquals("This NAS wants a user name and a password")
        onNodeWithTag("nas_password").performTextInput("pass")
        onNodeWithTag("nas_sign_in").assertIsNotEnabled() // whose password?
    }

    @Test fun signingInSendsWhatWasTyped() = runComposeUiTest {
        val sent = mutableListOf<String>()
        val actions = object : NasActions by NoNasActions {
            override fun signIn(address: String, share: String, user: String, password: String) { sent += "$address|$share|$user|$password" }
        }
        setContent { BackseatTheme(false) { NasScreen(NasUi(NasStatus(), places = emptyList()), actions) {} } }
        onNodeWithTag("nas_address").performTextInput(" 10.0.0.2 ")
        onNodeWithTag("nas_share").performTextInput("video")
        onNodeWithTag("nas_user").performTextInput("me")
        onNodeWithTag("nas_password").performTextInput(" pass ")
        onNodeWithTag("nas_sign_in").assertIsEnabled().performClick()
        assertEquals(listOf("10.0.0.2|video|me| pass "), sent) // a password may begin or end with a space
    }
}
