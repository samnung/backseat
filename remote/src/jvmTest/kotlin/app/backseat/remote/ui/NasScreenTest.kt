package app.backseat.remote.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
        for (next in listOf(ticked, ticked.copy(fetching = "Bluey", fetchedBytes = 1, fetchingBytes = 2), ticked.copy(wait = NasWait.Battery), ticked.copy(looking = true), ticked.copy(problem = NasProblem.NotFound))) {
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

    @Test fun signingInNeedsAllFour() = runComposeUiTest {
        val sent = mutableListOf<String>()
        val actions = object : NasActions by NoNasActions {
            override fun signIn(address: String, share: String, user: String, password: String) { sent += "$address|$share|$user|$password" }
        }
        setContent { BackseatTheme(false) { NasScreen(NasUi(NasStatus(), places = emptyList()), actions) {} } }
        onNodeWithTag("nas_address").performTextInput(" 10.0.0.2 ")
        onNodeWithTag("nas_share").performTextInput("video")
        onNodeWithTag("nas_user").performTextInput("me")
        onNodeWithTag("nas_sign_in").assertIsNotEnabled()
        onNodeWithTag("nas_password").performTextInput(" pass ")
        onNodeWithTag("nas_sign_in").assertIsEnabled().performClick()
        assertEquals(listOf("10.0.0.2|video|me| pass "), sent) // a password may begin or end with a space
    }
}
