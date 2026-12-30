package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import app.backseat.protocol.PlayerState
import app.backseat.remote.FakeConnector
import app.backseat.remote.FakeHostStore
import app.backseat.remote.Haptics
import app.backseat.remote.PLAYER_ID
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.net.Discovery
import app.backseat.remote.pairingStore
import app.backseat.remote.pairingWith
import app.backseat.remote.videos.FakePlayerFiles
import app.backseat.remote.videos.MemoryChoice
import app.backseat.remote.videos.PhoneFixture
import app.backseat.remote.videos.PhoneVideo
import app.backseat.remote.videos.PlayerVideo
import app.backseat.remote.videos.SyncStatus
import app.backseat.remote.videos.SyncWait
import app.backseat.remote.videos.VideoSync
import app.backseat.remote.videos.film
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal fun phoneVideo(name: String, folder: String = "", playable: Boolean = true) =
    PhoneVideo("/m/$folder/$name", folder, name, 300_000_000, name, 754_000, playable)

internal fun playerVideo(name: String, folder: String = "", skipped: Boolean = false) = PlayerVideo("id-$name", name, folder, name, 1_240_000_000, skipped)

internal val everySyncStatus: List<SyncStatus> = listOf(
    SyncStatus.Off, SyncStatus.Looking, SyncStatus.Ask(7, 3_240_000_000), SyncStatus.Copying(2, 7, 1_100_000_000, 3_240_000_000),
    SyncStatus.Same(), SyncStatus.Same(1), SyncStatus.Same(12), SyncStatus.NoRoom(1_250_000_000), SyncStatus.NoRoom(1_250_000_000, onPlayer = true), SyncStatus.Trouble,
    SyncStatus.Ask(12, 13_240_000_000, 11, 12_100_000_000), SyncStatus.Copying(12, 17, 1_100_000_000, 13_240_000_000, toPlayer = true),
) + SyncWait.entries.map { SyncStatus.Waiting(it) }

@OptIn(ExperimentalTestApi::class)
class PhoneVideosScreenTest {
    private val events = mutableListOf<String>()

    private fun ComposeUiTest.show(status: () -> SyncStatus, videos: List<PhoneVideo>? = emptyList(), w: Int = 390, h: Int = 844) = setContent {
        Box(Modifier.size(w.dp, h.dp)) {
            PhoneVideosScreen(
                videos, status(), Thumbs({ null }), onPlay = { events += "play ${it.name}" }, onRemove = { events += "remove ${it.name}" },
                onSync = { events += "sync $it" }, onCopyNow = { events += "now" }, onBackButton = { events += "back" },
            )
        }
    }

    @Test fun aTapPlaysAndRemovingAsksFirst() = runComposeUiTest {
        show({ SyncStatus.Same() }, listOf(phoneVideo("a.mp4"), phoneVideo("old.mkv", "Old", playable = false)))
        onNodeWithTag("phone_video_a.mp4").performClick()
        onNodeWithTag("phone_video_old.mkv").assertIsNotEnabled()
        onNodeWithText("Old").assertExists()
        onNodeWithTag("remove_a.mp4").performClick()
        assertEquals(listOf("play a.mp4"), events)
        onNodeWithTag("remove_no").performClick()
        onNodeWithTag("remove_a.mp4").performClick()
        onNodeWithTag("remove_yes").performClick()
        assertEquals(listOf("play a.mp4", "remove a.mp4"), events)
    }

    @Test fun theCardAsksAndOffersWhatThereIsToDo() = runComposeUiTest {
        var status by mutableStateOf<SyncStatus>(SyncStatus.Ask(7, 3_240_000_000))
        show({ status })
        onNodeWithTag("sync_detail").assertTextEquals("7 videos (3.2 GB) would be copied to this phone. New ones will then be copied by themselves.")
        status = SyncStatus.Ask(0, 0, 1, 450_000_000)
        onNodeWithTag("sync_detail").assertTextEquals("1 video (450 MB) would be copied to the player. New ones will then be copied by themselves.")
        onNodeWithTag("sync_on").performClick()
        onNodeWithTag("sync_off").performClick()
        status = SyncStatus.Off
        onNodeWithTag("sync_on").performClick()
        onNodeWithTag("sync_off").assertDoesNotExist()
        status = SyncStatus.Waiting(SyncWait.Hotspot)
        onNodeWithTag("sync_now").performClick()
        status = SyncStatus.Copying(2, 7, 1_100_000_000, 3_240_000_000)
        onNodeWithTag("sync_line").assertTextEquals("Copying 2 of 7 to this phone")
        onNodeWithTag("sync_now").assertDoesNotExist()
        onNodeWithTag("sync_off").performClick()
        assertEquals(listOf("sync true", "sync false", "sync true", "now", "sync false"), events)
    }

    @Test fun addingOffersBothPlacesAndSaysHowItWent() = runComposeUiTest {
        val adder = object : VideoAdder {
            override val status = MutableStateFlow<AddStatus>(AddStatus.Idle)
            override fun fromPhotos() { events += "photos" }
            override fun fromFiles() { events += "files" }
        }
        setContent {
            Box(Modifier.size(320.dp, 568.dp)) {
                PhoneVideosScreen(emptyList(), SyncStatus.Same(), Thumbs({ null }), {}, {}, {}, {}, {}, adder = adder)
            }
        }
        onNodeWithTag("add_line").assertDoesNotExist()
        onNodeWithTag("add_photos").performClick()
        onNodeWithTag("add_files").performClick()
        assertEquals(listOf("photos", "files"), events)
        adder.status.value = AddStatus.Adding(3)
        onNodeWithTag("add_line").assertTextEquals("Adding 3 videos…")
        onNodeWithTag("add_photos").assertIsNotEnabled()
        adder.status.value = AddStatus.Failed(1)
        onNodeWithTag("add_line").assertTextEquals("1 video could not be added.")
        onNodeWithTag("add_files").assertIsEnabled()
    }

    @Test fun aTapChoosesOneVideoAndTheFolderKeyAll() = runComposeUiTest {
        var videos by mutableStateOf(listOf(playerVideo("a.mp4", "Films"), playerVideo("b.mp4", "Films", skipped = true), playerVideo("c.mp4")))
        setContent {
            Box(Modifier.size(390.dp, 844.dp)) {
                PhoneVideosScreen(emptyList(), SyncStatus.Same(), Thumbs({ null }), {}, {}, {}, {}, {}, playerOnly = videos, onSkip = { marks, skip -> events += "$marks $skip" })
            }
        }
        onNodeWithTag("player_video_a.mp4").assertIsSelected().performClick()
        onNodeWithTag("player_video_b.mp4").assertIsNotSelected().performClick()
        onNodeWithTag("skip_folder_").assertDoesNotExist() // a single video outside any folder needs no key for all
        onNodeWithTag("skip_folder_Films").performClick()
        videos = videos.map { it.copy(skipped = true) }
        waitForIdle()
        onNodeWithTag("skip_folder_Films").performClick()
        assertEquals(listOf("[a.mp4] true", "[b.mp4] false", "[a.mp4, b.mp4] true", "[a.mp4, b.mp4] false"), events)
    }

    @Test fun theEmptyBoxShowsOnItsRowInBothThemes() = runComposeUiTest {
        for (dark in listOf(false, true)) {
            setContent {
                BackseatTheme(dark) {
                    Box(Modifier.size(390.dp, 844.dp)) {
                        PhoneVideosScreen(emptyList(), SyncStatus.Same(1), Thumbs({ null }), {}, {}, {}, {}, {}, playerOnly = listOf(playerVideo("a.mp4", skipped = true)))
                    }
                }
            }
            val c = backseatColors(dark)
            assertTrue(c.segOff != c.key)
            assertTrue(onNodeWithTag("wanted_a.mp4", useUnmergedTree = true).captureToImage().has(c.segOff), "dark=$dark")
        }
    }

    @Test fun everyStatusFitsTheNarrowestPhone() = runComposeUiTest {
        var status by mutableStateOf(everySyncStatus.first())
        show({ status }, w = 320, h = 568)
        for (each in everySyncStatus) {
            status = each
            waitForIdle()
            val card = onNodeWithTag("sync_card").getBoundsInRoot()
            assertTrue(card.left >= 0.dp && card.right <= 320.dp && card.bottom <= 568.dp, "$each $card")
        }
    }

    @Test fun sizesReadAsPhonesCountThem() = runComposeUiTest {
        var shown = emptyList<String>()
        setContent { shown = listOf(0L, 700_000, 450_000_000, 999_400_000, 999_600_000, 3_240_000_000, 11_960_000_000).map { formatBytes(it) } }
        assertEquals(listOf("1 MB", "1 MB", "450 MB", "999 MB", "1.0 GB", "3.2 GB", "12.0 GB"), shown)
    }

    // --- In the app ---

    private class Rig(wanted: Boolean?) {
        val fixture = PhoneFixture(Dispatchers.Default)
        val files = FakePlayerFiles(Triple("Cars", "red.mp4", film(1)))
        val connector = FakeConnector().also {
            it.fileLink = files::link
            it.libraryResult = library("Animals" to listOf(video("a")))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val sync = VideoSync(connector, fixture.phone, MemoryChoice(wanted), Dispatchers.Default, powered = { true })
        val vm = RemoteViewModel(
            connector, Discovery(connector, listOf("h")), FakeHostStore(), pairingStore(pairingWith(PLAYER_ID)), "Test", scope,
            silenceTimeoutMs = 3_600_000, videoSync = sync,
        )
        val player = FakeVideoPlayer()
        val haptics = object : Haptics { override fun tick() {} }
        fun end() { vm.stop(); scope.cancel() }
    }

    private fun ComposeUiTest.show(rig: Rig) = setContent {
        Box(Modifier.size(390.dp, 844.dp)) { RemoteApp(rig.vm, rig.haptics, videoPlayer = rig.player) }
    }

    private fun ComposeUiTest.connect(rig: Rig, player: PlayerState = PlayerState(filesAvailable = true)) {
        rig.connector.answering = setOf("h")
        waitUntil(timeoutMillis = 10_000) { rig.connector.links.isNotEmpty() }
        rig.connector.links.last().push(player)
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player != null && rig.vm.ui.value.library != null }
    }

    @Test fun withoutAPlayerThisPhonesVideosPlay() = runComposeUiTest {
        val rig = Rig(wanted = true)
        rig.fixture.put("own.mp4", film(2))
        runBlocking { rig.fixture.phone.refresh() }
        show(rig)
        rig.vm.start()
        onNodeWithTag("btn_videos").assertIsEnabled().performClick()
        onNodeWithTag("place_player").assertDoesNotExist()
        onNodeWithTag("phone_video_own.mp4").performClick()
        waitForIdle()
        assertEquals(listOf("/docs/Movies/own.mp4"), rig.player.opened.map { it.first })
        rig.end()
    }

    @Test fun aVideoGoesOnWhenThePlayerComesOrGoes() = runComposeUiTest {
        val rig = Rig(wanted = true)
        rig.fixture.put("own.mp4", film(2))
        runBlocking { rig.fixture.phone.refresh() }
        show(rig)
        rig.vm.start()
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("phone_video_own.mp4").performClick()
        onNodeWithTag("phone_player").assertIsDisplayed()
        connect(rig)
        waitForIdle()
        onNodeWithTag("phone_player").assertIsDisplayed()
        assertEquals(1, rig.player.opened.size)
        assertEquals(0, rig.player.closed)
        rig.end()
    }

    @Test fun agreedOnceTheVideoIsCopiedShownAndPlayed() = runComposeUiTest {
        val rig = Rig(wanted = null)
        show(rig)
        rig.vm.start()
        connect(rig)
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("video_row_a").assertExists() // the player's first, as ever
        onNodeWithTag("place_phone").performClick()
        onNodeWithTag("place_phone").assertIsSelected()
        waitUntil(timeoutMillis = 5_000) { rig.sync.status.value is SyncStatus.Ask }
        waitForIdle()
        onNodeWithTag("sync_on").performClick()
        waitUntil(timeoutMillis = 5_000) { rig.sync.status.value == SyncStatus.Same() }
        waitForIdle()
        onNodeWithTag("phone_video_red.mp4").performClick()
        waitForIdle()
        assertEquals(listOf("/docs/Movies/Cars/red.mp4"), rig.player.opened.map { it.first })
        rig.end()
    }

    @Test fun nothingIsCopiedWhileAVideoPlaysOnThePlayer() = runComposeUiTest {
        val rig = Rig(wanted = true)
        show(rig)
        rig.vm.start()
        connect(rig, PlayerState(filesAvailable = true, playing = true))
        waitUntil(timeoutMillis = 5_000) { rig.sync.status.value == SyncStatus.Waiting(SyncWait.Busy) }
        assertEquals(0, rig.connector.fileOpens)
        rig.connector.links.last().push(PlayerState(filesAvailable = true, playing = false))
        waitUntil(timeoutMillis = 5_000) { rig.sync.status.value == SyncStatus.Same() }
        rig.end()
    }

    @Test fun theSwitchShowsWhenThePlayerComesWhileTheListIsOpen() = runComposeUiTest {
        val rig = Rig(wanted = false)
        repeat(12) { rig.fixture.put("own $it.mp4", film(it)) }
        show(rig)
        rig.vm.start()
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("place_phone").assertDoesNotExist()
        connect(rig)
        waitForIdle()
        onNodeWithTag("place_phone").assertIsDisplayed()
        onNodeWithTag("sync_card").assertIsDisplayed()
        rig.end()
    }

    @Test fun aPictureMissedOnceIsAskedForAgain() = runComposeUiTest {
        var asked = 0
        val thumbs = Thumbs({ if (++asked == 1) null else jpegBytes() })
        setContent {
            Box(Modifier.size(390.dp, 844.dp)) {
                PhoneVideosScreen(emptyList(), SyncStatus.Same(1), thumbs, {}, {}, {}, {}, {}, playerOnly = listOf(playerVideo("a.mp4")))
            }
        }
        waitUntil(timeoutMillis = 5_000) { asked == 1 }
        mainClock.advanceTimeBy(2_100)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("thumb_image_id-a.mp4", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, asked)
    }

    @Test fun losingThePlayerKeepsThisPhonesListOpen() = runComposeUiTest {
        val rig = Rig(wanted = true)
        show(rig)
        rig.vm.start()
        connect(rig)
        onNodeWithTag("btn_videos").performClick()
        onNodeWithTag("place_phone").performClick()
        rig.connector.answering = emptySet()
        rig.connector.links.last().close()
        waitUntil(timeoutMillis = 5_000) { rig.vm.ui.value.player == null }
        waitForIdle()
        onNodeWithTag("phone_videos").assertExists()
        onNodeWithTag("btn_back").performClick()
        onNodeWithTag("btn_videos").assertExists()
        rig.end()
    }
}
