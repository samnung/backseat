package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.backseat.protocol.Command
import app.backseat.protocol.NasReply
import app.backseat.protocol.NasRequest
import app.backseat.protocol.NasStatus
import app.backseat.remote.FakeConnector
import app.backseat.remote.FakeHostStore
import app.backseat.remote.FakeSoundOutput
import app.backseat.remote.SoundStatus
import app.backseat.remote.PLAYER_ID
import app.backseat.remote.pairingStore
import app.backseat.remote.pairingWith
import app.backseat.remote.Haptics
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.Transport
import app.backseat.remote.ble.BluetoothFinder
import app.backseat.remote.ble.FakeBleCentral
import app.backseat.remote.ble.FakePlayer
import app.backseat.protocol.Request
import app.backseat.remote.pairing.PairingStore
import app.backseat.remote.net.Discovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class RemoteAppTest {
    private class CountingHaptics : Haptics {
        @Volatile var ticks = 0
        override fun tick() { ticks++ }
    }

    private class Rig(
        hosts: List<String> = listOf("h"),
        store: FakeHostStore = FakeHostStore(),
        bluetooth: ((PairingStore) -> BluetoothFinder)? = null,
        paired: Boolean = true,
    ) {
        val connector = FakeConnector().apply {
            answering = setOf(hosts.first())
            libraryResult = library("Animals" to listOf(video("a"), video("x", playable = false)))
        }
        // The view model wants one thread: the compose test sets Main to its own dispatcher.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val pairings = pairingStore(if (paired) pairingWith(PLAYER_ID) else null)
        val vm = RemoteViewModel(
            connector, Discovery(connector, hosts), store, pairings, "Test", scope,
            silenceTimeoutMs = 3_600_000, bluetooth = bluetooth?.invoke(pairings), soundOutput = FakeSoundOutput(),
        )
        val haptics = CountingHaptics()
        val link get() = connector.links.last()
    }

    private fun androidx.compose.ui.test.ComposeUiTest.connect(rig: Rig) {
        rig.vm.start()
        waitUntil(timeoutMillis = 5_000) { rig.connector.links.isNotEmpty() }
        rig.link.push(playing())
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player != null && rig.vm.ui.value.library != null }
    }

    @Test fun pressSendsCommandAndTicksOnceAndChangesNothingUntilAndroidReplies() = runComposeUiTest {
        val rig = Rig()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        onNodeWithTag("btn_lock").assertContentDescriptionEquals("Lock off")
        onNodeWithTag("btn_lock").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.link.sent.isNotEmpty() }
        assertEquals(listOf<Command>(Command.SetLock(true)), rig.link.sent.toList())
        assertEquals(1, rig.haptics.ticks)
        onNodeWithTag("btn_lock").assertContentDescriptionEquals("Lock off")
        rig.link.push(playing(locked = true))
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player?.locked == true }
        onNodeWithTag("btn_lock").assertContentDescriptionEquals("Lock on")
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun theSoundKeyTurnsTheSoundOnAndOffWithATick() = runComposeUiTest {
        val rig = Rig()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        rig.link.push(playing().copy(soundAvailable = true))
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player?.soundAvailable == true }
        onNodeWithTag("btn_sound").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.vm.sound.value == SoundStatus.On }
        assertEquals(1, rig.haptics.ticks)
        onNodeWithTag("btn_sound").assertContentDescriptionEquals("Sound on").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.vm.sound.value == SoundStatus.Off }
        assertEquals(emptyList(), rig.link.sent.toList())
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun theSixthDigitReachesSubmitCode() = runComposeUiTest {
        val rig = Rig(paired = false)
        rig.connector.pairingOpen = true
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        rig.vm.start()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.pairing == PairingHint.EnterCode }
        onNodeWithTag("code_headline").assertTextEquals("Enter the code shown on the player")
        for (d in "00012") onNodeWithTag("key_$d").performClick()
        waitForIdle()
        assertEquals(emptyList(), rig.connector.pairCalls.toList())
        onNodeWithTag("key_3").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.connector.pairCalls.isNotEmpty() }
        assertEquals(listOf("h" to "000123"), rig.connector.pairCalls.toList())
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun videosFlowPlaysAVideoAndReturnsToMain() = runComposeUiTest {
        val rig = Rig()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("video_row_a").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.link.sent.isNotEmpty() }
        assertEquals(listOf<Command>(Command.PlayVideo("a")), rig.link.sent.toList())
        onNodeWithTag("btn_videos").assertExists() // back on the main screen
        assertEquals(2, rig.haptics.ticks) // one per press: Videos, then the row
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun thePlatformsBackClosesOnlyTheVideosScreen() = runComposeUiTest {
        // Android's system Back: the platform hands its handler in; iOS and desktop pass none.
        val rig = Rig()
        var enabled: Boolean? = null
        var back: (() -> Unit)? = null
        setContent {
            Box(Modifier.size(390.dp, 844.dp)) {
                RemoteApp(rig.vm, rig.haptics, systemBack = { on, onBack -> enabled = on; back = onBack })
            }
        }
        connect(rig)
        waitForIdle()
        assertEquals(false, enabled) // on the main screen Back is the system's: it leaves the app
        onNodeWithTag("btn_videos").performClick()
        waitForIdle()
        assertEquals(true, enabled)
        back!!.invoke()
        waitForIdle()
        onNodeWithTag("btn_videos").assertExists() // back on the main screen
        assertEquals(false, enabled)
        assertEquals(1, rig.haptics.ticks) // the Videos press; the system gives its own feedback for Back
        assertEquals(emptyList(), rig.link.sent.toList())
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun leavingConnectedClosesTheVideosScreen() = runComposeUiTest {
        val rig = Rig()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("video_row_a").assertExists()
        rig.link.close()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player == null }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTagCount("btn_videos") == 1 }
        onNodeWithTag("status_line").assertExists()
        rig.vm.stop(); rig.scope.cancel()
    }

    /** On the NAS page of a player that is [signedIn] to one or not; what it is asked for goes to [asked]. */
    private fun androidx.compose.ui.test.ComposeUiTest.onNas(rig: Rig, signedIn: Boolean = false, asked: MutableList<NasRequest> = mutableListOf()) {
        var status = if (signedIn) NasStatus(address = "nas", share = "Video", root = "TV") else NasStatus()
        rig.connector.nasAnswers = { request ->
            asked += request
            if (request is NasRequest.SignIn) status = NasStatus(address = request.address, share = request.share)
            when (request) {
                NasRequest.Find -> NasReply.Places(emptyList())
                is NasRequest.Folders -> NasReply.Inside(listOf("TV"))
                else -> NasReply.Now(status)
            }
        }
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        rig.link.push(playing().copy(fetchesFromNas = true))
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player?.fetchesFromNas == true }
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("btn_nas").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTagCount(if (signedIn) "nas_card" else "nas_password") == 1 }
    }

    @Test fun thePasswordManagersPageDoesNotTakeTheNasFormAway() = runComposeUiTest {
        val rig = Rig()
        val asked = java.util.concurrent.CopyOnWriteArrayList<NasRequest>()
        onNas(rig, asked = asked)
        onNodeWithTag("nas_address").performTextInput("192.168.1.5")
        onNodeWithTag("nas_share").performTextInput("Video")
        onNodeWithTag("nas_user").performTextInput("backseat")
        onNodeWithTag("nas_password").performClick().assertIsFocused()
        // Its page covers the app: iOS makes the app inactive, and the remote leaves the player.
        rig.vm.pause()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player == null }
        waitForIdle()
        onNodeWithTag("nas_password").assertIsFocused().performTextInput("secret")
        rig.vm.resume()
        waitUntil(timeoutMillis = 15_000) { rig.connector.links.size == 2 }
        rig.link.push(playing().copy(fetchesFromNas = true))
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTagCount("nas_lost") == 0 }
        onNodeWithTag("nas_sign_in").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { asked.any { it is NasRequest.SignIn } }
        assertEquals(NasRequest.SignIn("192.168.1.5", "Video", "backseat", "secret"), asked.first { it is NasRequest.SignIn })
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun backFromTheNasFormWithoutAConnectionGoesToTheMainScreen() = runComposeUiTest {
        val rig = Rig()
        onNas(rig)
        rig.vm.pause()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player == null }
        waitForIdle()
        onNodeWithTag("btn_back").performClick()
        onNodeWithTag("btn_videos").assertExists()
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun leavingConnectedClosesTheNasPageOnceSignedIn() = runComposeUiTest {
        val rig = Rig()
        onNas(rig, signedIn = true)
        rig.vm.pause()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTagCount("btn_videos") == 1 }
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun theSameHostComingBackKeepsTheThumbnailCache() = runComposeUiTest {
        val rig = Rig()
        rig.connector.thumbResult = pngBytes()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        onNodeWithTag("btn_videos").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.connector.thumbCalls.count { it.second == "a" } == 1 }
        onNodeWithTag("btn_back").performClick()
        onNodeWithTag("btn_videos").performClick()
        waitForIdle()
        assertEquals(1, rig.connector.thumbCalls.count { it.second == "a" }) // kept while the same connection lives
        onNodeWithTag("btn_back").performClick()
        // The app is left and opened again (or the link drops): the host goes away and the same one comes back.
        rig.link.close()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player == null }
        waitUntil(timeoutMillis = 15_000) { rig.connector.links.size == 2 }
        rig.link.push(playing())
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player != null }
        onNodeWithTag("btn_videos").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("thumb_image_a", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        waitForIdle()
        assertEquals(listOf("h"), rig.connector.thumbCalls.filter { it.second == "a" }.map { it.first })
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun aNewHostStartsWithAnEmptyThumbnailCache() = runComposeUiTest {
        val rig = Rig(hosts = listOf("h", "h2"))
        rig.connector.thumbResult = pngBytes()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        onNodeWithTag("btn_videos").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.connector.thumbCalls.count { it.second == "a" } == 1 }
        onNodeWithTag("btn_back").performClick()
        // The Android is found at another address.
        rig.connector.answering = setOf("h2")
        rig.link.close()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player == null }
        waitUntil(timeoutMillis = 15_000) { rig.connector.links.size == 2 }
        rig.link.push(playing())
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player != null }
        onNodeWithTag("btn_videos").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.connector.thumbCalls.count { it.second == "a" } == 2 }
        assertEquals(listOf("h", "h2"), rig.connector.thumbCalls.filter { it.second == "a" }.map { it.first })
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun theMainScreenShowsTheCurrentVideosThumbnailThroughTheSharedCache() = runComposeUiTest {
        val rig = Rig()
        rig.connector.thumbResult = jpegBytes()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("top_thumb", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        // Going to the list and back reuses the decoded thumbnail: no second fetch.
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("btn_back").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("top_thumb", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        waitForIdle()
        assertEquals(1, rig.connector.thumbCalls.toList().count { it.second == "v1" })
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun theCameraPictureReachesTheMainScreenAndGoesWhenTheCameraIsOff() = runComposeUiTest {
        val rig = Rig()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        rig.link.push(playing(cameraOn = true))
        waitUntil(timeoutMillis = 5_000) { rig.connector.cameras.isNotEmpty() }
        rig.connector.cameras.last().push(jpegBytes())
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("camera_view", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        rig.link.push(playing(cameraOn = false))
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("camera_view", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        onNodeWithText("Farm animals 03").assertExists()
        assertNull(rig.vm.cameraFrame.value)
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun theAppFollowsTheSystemsLightOrDarkSetting() = runComposeUiTest {
        val rig = Rig()
        var dark by mutableStateOf(false)
        setContent { Box(Modifier.size(390.dp, 844.dp).testTag("root")) { RemoteApp(rig.vm, rig.haptics, dark) } }
        fun ground() = onNodeWithTag("root").captureToImage().toPixelMap()[1, 400]
        assertEquals(LightColors.ground, ground())
        dark = true
        assertEquals(DarkColors.ground, ground())
        rig.vm.stop(); rig.scope.cancel()
    }

    @Test fun overBluetoothTheVideosHaveNoThumbnailsAndStillPlay() = runComposeUiTest {
        val central = FakeBleCentral()
        val player = central.add(FakePlayer("p").apply { knows(pairingWith(PLAYER_ID)) })
        val rig = Rig(bluetooth = { BluetoothFinder(central, it, "Test") })
        rig.connector.thumbResult = pngBytes()
        setContent { Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics) } }
        connect(rig)
        waitUntil(timeoutMillis = 5_000) { player.connections.isNotEmpty() && player.connection.inSession }
        central.connection.state(playing()) // a Bluetooth link beside Wi-Fi
        onNodeWithTag("btn_videos").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("thumb_image_a", useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        // Wi-Fi goes: Bluetooth at once, and the list stays open, every row without a thumbnail.
        rig.connector.answering = emptySet()
        rig.link.close()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.transport == Transport.Bluetooth }
        waitForIdle()
        onNodeWithTag("video_row_a").assertExists()
        assertEquals(0, onAllNodesWithTag("thumb_image_a", useUnmergedTree = true).fetchSemanticsNodes().size)
        onNodeWithTag("thumb_placeholder_a", useUnmergedTree = true).assertExists()
        onNodeWithTag("video_row_a").performClick()
        waitUntil(timeoutMillis = 5_000) { central.connection.requests.contains(Request.Cmd(Command.PlayVideo("a"))) }
        onNodeWithTag("status_line").assertTextEquals("Bluetooth")
        rig.vm.stop(); rig.scope.cancel()
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTagCount(tag: String) =
        onAllNodesWithTag(tag).fetchSemanticsNodes().size
}
