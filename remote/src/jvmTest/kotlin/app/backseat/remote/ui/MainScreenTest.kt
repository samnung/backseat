package app.backseat.remote.ui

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
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import app.backseat.protocol.Command
import app.backseat.protocol.SEEK_STEP_MS
import app.backseat.remote.CodeNote
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.SoundStatus
import app.backseat.remote.Transport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MainScreenTest {
    private val portrait = Modifier.size(390.dp, 844.dp)

    @Test fun statusCopy() = runComposeUiTest {
        // The header's word, and the message in the picture area (wording approved with the restyle).
        val hint = "Is the hotspot on?\nBackseat keeps looking for the player."
        var ui by mutableStateOf(RemoteUiState(ConnectionStatus.Searching))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("status_line").assertTextEquals("Searching…")
        onNodeWithTag("status_headline", useUnmergedTree = true).assertTextEquals("Not connected")
        onNodeWithTag("status_detail", useUnmergedTree = true).assertTextEquals(hint)
        ui = RemoteUiState(ConnectionStatus.NotConnected)
        onNodeWithTag("status_line").assertTextEquals("Not connected")
        onNodeWithTag("status_headline", useUnmergedTree = true).assertTextEquals("Not connected")
        onNodeWithTag("status_detail", useUnmergedTree = true).assertTextEquals(hint)
        ui = RemoteUiState(ConnectionStatus.VersionMismatch)
        onNodeWithTag("status_line").assertTextEquals("Not connected")
        onNodeWithTag("status_headline", useUnmergedTree = true).assertTextEquals("Update the app on both phones")
        onNodeWithTag("status_detail", useUnmergedTree = true).assertDoesNotExist()
        ui = connected()
        onNodeWithTag("status_line").assertTextEquals("Connected")
        onNodeWithTag("status_message").assertDoesNotExist()
    }

    @Test fun nightIsOfferedOnlyWithThePictureOfACameraThatCan() = runComposeUiTest {
        var player by mutableStateOf(playing(cameraOn = true).copy(nightAvailable = true))
        var transport by mutableStateOf(Transport.WiFi)
        setContent { Box(portrait) { MainScreen(connected(player).copy(transport = transport), jpegBytes(), {}, {}) } }
        onNodeWithTag("btn_night").assertIsDisplayed()
        player = player.copy(nightAvailable = false)
        onNodeWithTag("btn_night").assertDoesNotExist()
        player = player.copy(nightAvailable = true, cameraOn = false)
        onNodeWithTag("btn_night").assertDoesNotExist()
        player = player.copy(cameraOn = true)
        transport = Transport.Bluetooth
        onNodeWithTag("btn_night").assertDoesNotExist()
    }

    @Test fun nightTogglesAndSaysWhetherItIsOn() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        var player by mutableStateOf(playing(cameraOn = true).copy(nightAvailable = true))
        setContent { Box(portrait) { MainScreen(connected(player), jpegBytes(), { sent += it }, {}) } }
        onNodeWithTag("btn_night").assertContentDescriptionEquals("Night picture off")
        onNodeWithTag("btn_night").performClick()
        assertEquals<List<Command>>(listOf(Command.SetNight(true)), sent) // and the camera stays on
        player = player.copy(night = true)
        onNodeWithTag("btn_night").assertContentDescriptionEquals("Night picture on")
        onNodeWithTag("btn_night").performClick()
        assertEquals(Command.SetNight(false), sent.last())
    }

    @Test fun theLimitStepsRoundAndSaysWhatIsLeft() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        var player by mutableStateOf(playing())
        var transport by mutableStateOf(Transport.WiFi)
        setContent { Box(portrait) { MainScreen(connected(player).copy(transport = transport), null, { sent += it }, {}) } }
        onNodeWithTag("btn_episodes").assertDoesNotExist() // an older player
        player = player.copy(limitsEpisodes = true)
        onNodeWithTag("btn_episodes").assertContentDescriptionEquals("No episode limit")
        onNodeWithText("Limit", useUnmergedTree = true).assertExists()
        for ((left, next) in listOf(null to 1, 1 to 2, 2 to 3, 3 to 5, 4 to 5, 5 to null)) {
            player = player.copy(episodesLeft = left)
            if (left != null) onNodeWithText("$left left", useUnmergedTree = true).assertExists()
            onNodeWithTag("btn_episodes").performClick()
            assertEquals(Command.SetEpisodeLimit(next), sent.last()) // and nothing reached the picture under it
        }
        onNodeWithTag("btn_episodes").assertContentDescriptionEquals("Stops after 5 episodes")
        transport = Transport.Bluetooth
        onNodeWithTag("btn_episodes").assertIsDisplayed().performClick()
        assertEquals(7, sent.size)
    }

    @Test fun theEndOfTheEpisodesIsSaidAndPlayGoesOn() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        val player = playing(title = null, videoId = null, locked = true).copy(limitsEpisodes = true, episodesOver = true)
        setContent { Box(portrait) { MainScreen(connected(player), null, { sent += it }, {}) } }
        onNodeWithTag("video_title", useUnmergedTree = true).assertTextEquals("Episodes over")
        onNodeWithTag("btn_playpause").performClick()
        assertEquals(1, sent.size)
    }

    @Test fun soundIsOfferedOnWiFiByAPlayerThatHasIt() = runComposeUiTest {
        var player by mutableStateOf(playing().copy(soundAvailable = true)) // whether or not the camera is on
        var transport by mutableStateOf(Transport.WiFi)
        var sound by mutableStateOf<SoundStatus?>(SoundStatus.Off)
        setContent { Box(portrait) { MainScreen(connected(player).copy(transport = transport), null, {}, {}, sound = sound) } }
        onNodeWithTag("btn_sound").assertIsDisplayed()
        player = player.copy(cameraOn = true)
        onNodeWithTag("btn_sound").assertIsDisplayed()
        player = player.copy(soundAvailable = false)
        onNodeWithTag("btn_sound").assertDoesNotExist()
        player = player.copy(soundAvailable = true)
        transport = Transport.Bluetooth
        onNodeWithTag("btn_sound").assertDoesNotExist()
        transport = Transport.WiFi
        sound = null // a remote without a speaker
        onNodeWithTag("btn_sound").assertDoesNotExist()
    }

    @Test fun soundThatIsOnCanBeTurnedOffWhateverTheConnectionDoes() = runComposeUiTest {
        val asked = mutableListOf<Boolean>()
        var ui by mutableStateOf(connected())
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}, sound = SoundStatus.Lost, onSound = { asked += it }) } }
        val all = statuses.map { it.ui } + connected() +
            RemoteUiState(ConnectionStatus.Searching, pairing = PairingHint.EnterCode)
        for (state in all) {
            ui = state
            onNodeWithTag("btn_sound").assertIsDisplayed().performClick()
        }
        assertEquals(all.map { false }, asked)
    }

    @Test fun soundTogglesAndSaysWhatItDoes() = runComposeUiTest {
        val asked = mutableListOf<Boolean>()
        val sent = mutableListOf<Command>()
        var sound by mutableStateOf(SoundStatus.Off)
        setContent {
            Box(portrait) {
                MainScreen(connected(playing().copy(soundAvailable = true)), null, { sent += it }, {}, sound = sound, onSound = { asked += it })
            }
        }
        onNodeWithTag("btn_sound").assertContentDescriptionEquals("Sound off").performClick()
        assertEquals(listOf(true), asked)
        sound = SoundStatus.On
        onNodeWithTag("btn_sound").assertContentDescriptionEquals("Sound on").performClick()
        assertEquals(listOf(true, false), asked)
        sound = SoundStatus.Lost
        onNodeWithTag("btn_sound").assertContentDescriptionEquals("Sound on, nothing heard")
        onNodeWithText("No sound", useUnmergedTree = true).assertExists()
        sound = SoundStatus.Muted
        onNodeWithTag("btn_sound").assertContentDescriptionEquals("Sound on, but this phone's volume is off")
        onNodeWithText("Phone muted", useUnmergedTree = true).assertExists()
        assertTrue(sent.isEmpty()) // the press never reaches the picture under it
    }

    @Test fun lightWorksWhileSleeping() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        setContent { Box(portrait) { MainScreen(connected(playing(sleeping = true, cameraOn = true)), jpegBytes(), { sent += it }, {}) } }
        onNodeWithTag("btn_bright_up").performClick()
        assertEquals<List<Command>>(listOf(Command.BrightnessStep(1)), sent)
    }

    @Test fun bluetoothCopy() = runComposeUiTest {
        // The brief's wording, verbatim.
        var ui by mutableStateOf(connected().copy(transport = Transport.Bluetooth))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("status_line").assertTextEquals("Bluetooth")
        onNodeWithTag("status_headline", useUnmergedTree = true).assertTextEquals("No picture over Bluetooth")
        onNodeWithTag("status_detail", useUnmergedTree = true).assertTextEquals("Join the same Wi-Fi as the player to see the camera.")
        for (status in listOf(ConnectionStatus.Searching, ConnectionStatus.NotConnected)) {
            ui = RemoteUiState(status, pairing = PairingHint.PairThisPhone)
            onNodeWithTag("status_line").assertTextEquals("Not connected")
            onNodeWithTag("status_headline", useUnmergedTree = true).assertTextEquals("Pair this phone")
            onNodeWithTag("status_detail", useUnmergedTree = true)
                .assertTextEquals("On the player, open parent settings and tap “Add a remote”.")
        }
    }

    @Test fun pairThisPhoneShowsTheNewDetail() = runComposeUiTest {
        // Even with a note from an earlier try still set, the closed pairing mode shows only the message.
        val ui = RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.PairThisPhone, codeNote = CodeNote.NoMatch)
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("status_headline", useUnmergedTree = true).assertTextEquals("Pair this phone")
        onNodeWithTag("status_detail", useUnmergedTree = true).assertTextEquals("On the player, open parent settings and tap “Add a remote”.")
        onNodeWithTag("code_places").assertDoesNotExist()
        onNodeWithTag("code_note_headline", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun enterCodeShowsTheEntryInsteadOfTheControls() = runComposeUiTest {
        val codes = mutableListOf<String>()
        var ui by mutableStateOf(RemoteUiState(ConnectionStatus.Searching, pairing = PairingHint.EnterCode))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}, onCode = { codes += it }) } }
        onNodeWithTag("status_line").assertTextEquals("Not connected") // the header stays
        onNodeWithTag("code_headline").assertTextEquals("Enter the code shown on the player")
        for (tag in ALL_MAIN_TAGS) onNodeWithTag(tag).assertDoesNotExist()
        onNodeWithTag("status_message").assertDoesNotExist()
        for (d in "000123") onNodeWithTag("key_$d").performClick()
        assertEquals(listOf("000123"), codes)
        // The code is being tried: still the entry, now saying so, with the places filled.
        ui = RemoteUiState(ConnectionStatus.Searching, pairing = PairingHint.Pairing)
        onNodeWithTag("code_headline").assertTextEquals("Pairing…")
        onNodeWithTag("code_places").assertContentDescriptionEquals("Code, 6 of 6 digits entered: 0 0 0 1 2 3")
        // It did not match: empty again, with the note.
        ui = RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.EnterCode, codeNote = CodeNote.NoMatch)
        onNodeWithTag("code_headline").assertTextEquals("Enter the code shown on the player")
        onNodeWithTag("code_places").assertContentDescriptionEquals("Code, 0 of 6 digits entered")
        onNodeWithTag("code_note_headline", useUnmergedTree = true).assertTextEquals("That code did not match.")
        // Pairing mode closed meanwhile: back to the message.
        ui = RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.PairThisPhone, codeNote = CodeNote.NoMatch)
        onNodeWithTag("code_places").assertDoesNotExist()
        onNodeWithTag("status_headline", useUnmergedTree = true).assertTextEquals("Pair this phone")
    }

    @Test fun theCodeEntryFitsEveryIphoneSize() = runComposeUiTest {
        for ((w, h) in listOf(393 to 759, 734 to 372, 375 to 647, 667 to 375, 320 to 568)) {
            for (note in listOf(null, CodeNote.NoMatch, CodeNote.NotFinished)) {
                val ui = RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.EnterCode, codeNote = note)
                setContent { Box(Modifier.size(w.dp, h.dp).testTag("root")) { MainScreen(ui, null, {}, {}) } }
                val root = onNodeWithTag("root").getBoundsInRoot()
                val tags = listOf("code_headline", "code_places") + "0123456789".map { "key_$it" } + "key_delete" +
                    if (note != null) listOf("code_note_headline", "code_note_detail") else emptyList()
                for (tag in tags) {
                    val b = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
                    assertTrue(b.left >= root.left && b.top >= root.top && b.right <= root.right && b.bottom <= root.bottom, "$tag $b outside $root at ${w}x$h $note")
                }
                // Both lines of the note are in view, not scrolled out of their area, and end above the pad.
                if (note != null) {
                    onNodeWithTag("code_note_headline", useUnmergedTree = true).assertIsDisplayed()
                    onNodeWithTag("code_note_detail", useUnmergedTree = true).assertIsDisplayed()
                    if (h > w) {
                        val pad = onNodeWithTag("key_1").getBoundsInRoot()
                        val detail = onNodeWithTag("code_note_detail", useUnmergedTree = true).getBoundsInRoot()
                        assertTrue(detail.bottom <= pad.top, "the note runs into the pad at ${w}x$h $note")
                    }
                }
                for (key in "0123456789".map { "key_$it" } + "key_delete") onNodeWithTag(key).assertHeightIsAtLeast(BUTTON_MIN_HEIGHT)
            }
        }
    }

    @Test fun everyFinishedTryEmptiesThePlacesEvenIfBusyNeverFlipped() = runComposeUiTest {
        fun state(pairing: PairingHint, tries: Int, note: CodeNote? = null) =
            RemoteUiState(ConnectionStatus.NotConnected, pairing = pairing, codeNote = note, codeTries = tries)
        var ui by mutableStateOf(state(PairingHint.EnterCode, 0))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        for (d in "481926") onNodeWithTag("key_$d").performClick()
        onNodeWithTag("code_places").assertContentDescriptionEquals("Code, 6 of 6 digits entered: 4 8 1 9 2 6")
        // Being tried: the same count, busy: the places stay filled.
        ui = state(PairingHint.Pairing, 0)
        onNodeWithTag("code_places").assertContentDescriptionEquals("Code, 6 of 6 digits entered: 4 8 1 9 2 6")
        // The outcome: a new count.
        ui = state(PairingHint.EnterCode, 1, CodeNote.NoMatch)
        onNodeWithTag("code_places").assertContentDescriptionEquals("Code, 0 of 6 digits entered")
        for (d in "111111") onNodeWithTag("key_$d").performClick()
        // The conflated case: busy never seen true, the note the same, only the count is new.
        ui = state(PairingHint.EnterCode, 2, CodeNote.NoMatch)
        onNodeWithTag("code_places").assertContentDescriptionEquals("Code, 0 of 6 digits entered")
        // The same count and another note: nothing typed is lost.
        for (d in "12") onNodeWithTag("key_$d").performClick()
        ui = state(PairingHint.EnterCode, 2, CodeNote.NotFinished)
        onNodeWithTag("code_places").assertContentDescriptionEquals("Code, 2 of 6 digits entered: 1 2")
    }

    @Test fun overBluetoothEveryKeyWorksButThereIsNoPicture() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        var videos = 0
        val thumbCalls = java.util.concurrent.atomic.AtomicInteger()
        val t = Thumbs({ thumbCalls.incrementAndGet(); jpegBytes() })
        // The camera on (a Wi-Fi remote elsewhere watches) and a frame not cleared yet: still no picture here.
        val ui = connected(playing(cameraOn = true)).copy(transport = Transport.Bluetooth)
        setContent { Box(portrait) { MainScreen(ui, jpegBytes(), { sent += it }, { videos++ }, t) } }
        onNodeWithTag("btn_camera").assertDoesNotExist()
        onNodeWithTag("top_area").assertIsNotEnabled().performClick()
        assertEquals(emptyList(), sent)
        for (tag in ALL_MAIN_TAGS.filter { it.startsWith("btn_") && it != "btn_videos" }) {
            onNodeWithTag(tag).assertIsEnabled().performClick()
        }
        assertEquals(11, sent.size) // one command per key
        assertTrue(sent.none { it is Command.SetCamera })
        onNodeWithTag("btn_videos").assertIsEnabled().performClick()
        assertEquals(1, videos)
        onNodeWithText("Farm animals 03").assertExists()
        onNodeWithText("7 / 15").assertExists()
        waitForIdle()
        assertTrue(!pictureShown())
        assertTrue(!thumbShown())
        assertEquals(0, thumbCalls.get())
        t.close()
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
        var ui by mutableStateOf(connected(playing(locked = true, cameraOn = true)))
        setContent { Box(portrait) { MainScreen(ui, null, { sent += it }, {}) } }
        onNodeWithTag("btn_lock").performClick()
        ui = connected(playing(locked = true, sleeping = true, cameraOn = true))
        onNodeWithTag("btn_sleep").performClick()
        onNodeWithTag("top_area").performClick()
        assertEquals(listOf(Command.SetLock(false), Command.SetSleep(false), Command.SetCamera(false)), sent)
    }

    @Test fun lockIsDisabledWhileSleeping() = runComposeUiTest {
        // Sleep holds the lock and restores the one from before; a press could only clear that, unseen.
        val sent = mutableListOf<Command>()
        var ui by mutableStateOf(connected(playing(locked = true, sleeping = true)))
        setContent { Box(portrait) { MainScreen(ui, null, { sent += it }, {}) } }
        onNodeWithTag("btn_lock").assertIsNotEnabled().performClick()
        onNodeWithTag("btn_sleep").assertIsEnabled()
        assertEquals(emptyList(), sent)
        ui = connected(playing(locked = true, sleeping = false))
        onNodeWithTag("btn_lock").assertIsEnabled().performClick()
        assertEquals(listOf<Command>(Command.SetLock(false)), sent)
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
        val notConnected = listOf(ConnectionStatus.Searching, ConnectionStatus.NotConnected, ConnectionStatus.VersionMismatch).map { RemoteUiState(it) } +
            listOf(RemoteUiState(ConnectionStatus.Searching, pairing = PairingHint.PairThisPhone))
        for (ui in notConnected) {
            setContent { Box(portrait) { MainScreen(ui, null, { sent += it }, { videos++ }) } }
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
        val sent = mutableListOf<Command>()
        setContent {
            Box(portrait) { MainScreen(connected(playing(videoId = null, title = null, positionMs = 0, durationMs = 0, playing = false)), null, { sent += it }, {}) }
        }
        for (tag in listOf("btn_back10", "btn_fwd10", "btn_prev", "btn_next")) {
            onNodeWithTag(tag).assertIsNotEnabled()
        }
        for (tag in listOf("btn_playpause", "btn_vol_down", "btn_vol_up", "btn_bright_down", "btn_bright_up", "btn_lock", "btn_sleep", "btn_videos")) {
            onNodeWithTag(tag).assertIsEnabled()
        }
        onNodeWithTag("progress").assertTextContains("–", substring = true)
        onNodeWithText("Nothing playing").assertExists()
        // Play with nothing loaded: the Android resumes the last video (spec 6.5). The button still shows Play.
        onNodeWithTag("btn_playpause").assertContentDescriptionEquals("Play").performClick()
        assertEquals(listOf<Command>(Command.TogglePlay), sent)
        onNodeWithTag("btn_playpause").assertContentDescriptionEquals("Play")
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

    // --- The player's battery, in the header ---

    @Test fun theBatteryIsShownWhileConnectedWithItsLevelAndDescription() = runComposeUiTest {
        var ui by mutableStateOf(connected(playing(batteryPercent = 82)))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("player_battery").assertIsDisplayed().assertContentDescriptionEquals("Player battery 82 percent")
        onNodeWithTag("player_battery_level", useUnmergedTree = true).assertTextEquals("82%")
        onNodeWithTag("player_battery_glyph", useUnmergedTree = true).assertIsDisplayed()
        ui = connected(playing(batteryPercent = 82, charging = true))
        onNodeWithTag("player_battery").assertContentDescriptionEquals("Player battery 82 percent, charging")
        onNodeWithTag("player_battery_level", useUnmergedTree = true).assertTextEquals("82%")
        ui = connected(playing(batteryPercent = 100)).copy(transport = Transport.Bluetooth) // over Bluetooth too
        onNodeWithTag("player_battery").assertContentDescriptionEquals("Player battery 100 percent")
        onNodeWithTag("player_battery_level", useUnmergedTree = true).assertTextEquals("100%")
        ui = connected(playing(batteryPercent = 0))
        onNodeWithTag("player_battery").assertContentDescriptionEquals("Player battery 0 percent")
    }

    @Test fun theBatteryIsHiddenWhileItsLevelIsUnknown() = runComposeUiTest {
        var ui by mutableStateOf(connected(playing(batteryPercent = null)))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("player_battery").assertDoesNotExist()
        ui = connected(playing(batteryPercent = null, charging = true)) // plugged in, level unknown: still nothing
        onNodeWithTag("player_battery").assertDoesNotExist()
        ui = connected(playing(batteryPercent = 50))
        onNodeWithTag("player_battery").assertExists()
    }

    @Test fun theBatteryIsHiddenWhileNotConnected() = runComposeUiTest {
        // Even with a last state the view model still holds: a level that is no longer known is not shown.
        val last = playing(batteryPercent = 82)
        var ui by mutableStateOf(connected(last))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}) } }
        onNodeWithTag("player_battery").assertExists()
        for (status in listOf(ConnectionStatus.Searching, ConnectionStatus.NotConnected, ConnectionStatus.VersionMismatch)) {
            ui = RemoteUiState(status, last)
            onNodeWithTag("player_battery").assertDoesNotExist()
        }
        ui = RemoteUiState(ConnectionStatus.Searching, last, pairing = PairingHint.PairThisPhone)
        onNodeWithTag("player_battery").assertDoesNotExist()
    }

    @Test fun theBatteryWarnsAt20PercentOrLessUnlessCharging() {
        assertTrue(batteryWarns(20, charging = false))
        assertTrue(batteryWarns(0, charging = false))
        assertTrue(!batteryWarns(21, charging = false))
        assertTrue(!batteryWarns(100, charging = false))
        assertTrue(!batteryWarns(20, charging = true))
        assertTrue(!batteryWarns(3, charging = true))
    }

    @Test fun theBatteryIsDrawnInTheWarnColourOnlyWhenItWarns() = runComposeUiTest {
        for (dark in listOf(false, true)) {
            val c = backseatColors(dark)
            for ((percent, charging, warn) in listOf(Triple(20, false, true), Triple(21, false, false), Triple(20, true, false), Triple(5, true, false), Triple(82, false, false))) {
                setContent { BackseatTheme(dark) { Box(portrait) { MainScreen(connected(playing(batteryPercent = percent, charging = charging)), null, {}, {}) } } }
                val where = "$percent% charging=$charging dark=$dark"
                for (tag in listOf("player_battery_glyph", "player_battery_level")) {
                    val image = onNodeWithTag(tag, useUnmergedTree = true).captureToImage()
                    val (shown, other) = if (warn) c.warn to c.muted else c.muted to c.warn
                    assertTrue(image.has(shown), "$tag is not drawn in ${if (warn) "warn" else "muted"} at $where")
                    assertTrue(!image.has(other), "$tag is drawn in ${if (warn) "muted" else "warn"} at $where")
                }
            }
        }
    }

    @Test fun theGlyphIsFilledAsFarAsTheLevel() = runComposeUiTest {
        // The share of the glyph's width in the battery's colour grows with the level.
        fun fill(percent: Int): Int {
            setContent { Box(portrait) { MainScreen(connected(playing(batteryPercent = percent)), null, {}, {}) } }
            return onNodeWithTag("player_battery_glyph", useUnmergedTree = true).captureToImage().count(LightColors.muted)
        }
        val levels = listOf(0, 25, 50, 75, 100).map { it to fill(it) }
        for ((a, b) in levels.zipWithNext()) assertTrue(b.second > a.second, "the fill at ${b.first}% is not larger than at ${a.first}%: $levels")
    }

    @Test fun chargingAddsTheBolt() = runComposeUiTest {
        // The bolt is cut out of the fill with the ground's colour; without it the full battery is solid.
        fun groundInside(charging: Boolean): Int {
            setContent { Box(portrait) { MainScreen(connected(playing(batteryPercent = 100, charging = charging)), null, {}, {}) } }
            return onNodeWithTag("player_battery_glyph", useUnmergedTree = true).captureToImage().count(LightColors.ground, middleOnly = true)
        }
        assertTrue(groundInside(charging = true) > groundInside(charging = false))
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

    private fun androidx.compose.ui.test.ComposeUiTest.pictureShown() =
        onAllNodesWithTag("camera_view", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun topAreaShowsCameraWhenFramePresent() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(playing(cameraOn = true)), jpegBytes(2, 2), {}, {}) } }
        waitUntil(timeoutMillis = 5_000) { pictureShown() }
        onNodeWithContentDescription("Camera", useUnmergedTree = true).assertExists()
        // The title now stays under the picture, never over it.
        assertTitleBelowThePicture()
    }

    private fun androidx.compose.ui.test.ComposeUiTest.assertTitleBelowThePicture() {
        val top = onNodeWithTag("top_area").getBoundsInRoot()
        val title = onNodeWithTag("video_title", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(title.top >= top.bottom, "title $title over the picture $top")
    }

    @Test fun cameraOnWithoutAFrameYetShowsTheTitleWhenThereIsNoThumbnail() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(playing(cameraOn = true)), null, {}, {}) } }
        onNodeWithText("Farm animals 03").assertExists()
        assertTrue(!pictureShown())
    }

    @Test fun brokenCameraFrameFallsBackToTitle() = runComposeUiTest {
        setContent { Box(portrait) { MainScreen(connected(playing(cameraOn = true)), byteArrayOf(1, 2, 3), {}, {}) } }
        onNodeWithText("Farm animals 03").assertExists()
        assertTrue(!pictureShown())
    }

    @Test fun aTapOnThePictureTurnsTheCameraOff() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        setContent { Box(portrait) { MainScreen(connected(playing(cameraOn = true)), jpegBytes(), { sent += it }, {}) } }
        waitUntil(timeoutMillis = 5_000) { pictureShown() }
        onNodeWithTag("camera_view", useUnmergedTree = true).performClick()
        assertEquals(listOf<Command>(Command.SetCamera(false)), sent)
    }

    @Test fun aFrameIsIgnoredUnlessConnectedWithTheCameraOn() = runComposeUiTest {
        // A frame the view model has not cleared yet must not change the screen.
        val overBluetooth = connected(playing(cameraOn = true)).copy(transport = Transport.Bluetooth)
        val watching = connected(playing(cameraOn = true))
        val frame = jpegBytes()
        var shown by mutableStateOf(watching)
        setContent { Box(Modifier.size(393.dp, 759.dp)) { MainScreen(shown, frame, {}, {}) } }
        for (ui in listOf(connected(playing(cameraOn = false)), overBluetooth) + statuses.map { it.ui }) {
            shown = watching // the same frame, seen: what comes next is not a picture still being decoded
            waitUntil(timeoutMillis = 5_000) { pictureShown() }
            shown = ui
            waitForIdle()
            if (ui.status == ConnectionStatus.Connected) onNodeWithText("Farm animals 03").assertExists()
            onNodeWithTag("btn_back10").assertHeightIsAtLeast(88.dp) // the layout without a picture
            assertTrue(!pictureShown(), "picture shown for $ui")
        }
    }

    private val iphoneSizes = listOf(
        Triple(393, 759, true), Triple(734, 372, false), Triple(375, 647, true), Triple(667, 375, false),
    )
    /** A state with a message in the picture area: the header's word, the message's headline and detail. */
    private class Case(val ui: RemoteUiState, val word: String, val headline: String, val detail: String?) {
        override fun toString() = "${ui.status}/${ui.transport}/${ui.pairing}"
    }

    private val hotspotHint = "Is the hotspot on?\nBackseat keeps looking for the player."
    private val pairDetail = "On the player, open parent settings and tap “Add a remote”."
    private val bluetoothDetail = "Join the same Wi-Fi as the player to see the camera."

    /** Every state with a message; all but the last are not connected. */
    private val statuses = listOf(
        Case(RemoteUiState(ConnectionStatus.Searching), "Searching…", "Not connected", hotspotHint),
        Case(RemoteUiState(ConnectionStatus.NotConnected), "Not connected", "Not connected", hotspotHint),
        Case(RemoteUiState(ConnectionStatus.VersionMismatch), "Not connected", "Update the app on both phones", null),
        Case(RemoteUiState(ConnectionStatus.Searching, pairing = PairingHint.PairThisPhone), "Not connected", "Pair this phone", pairDetail),
        Case(RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.PairThisPhone), "Not connected", "Pair this phone", pairDetail),
        // The longest word while connected, with the widest battery.
        Case(connected(playing(batteryPercent = 100)).copy(transport = Transport.Bluetooth), "Bluetooth", "No picture over Bluetooth", bluetoothDetail),
    )

    /** Checks the layout; with [picture] the camera is on and a frame shown. Returns the top area's bounds. */
    private fun androidx.compose.ui.test.ComposeUiTest.assertMainLayout(
        w: Int,
        h: Int,
        status: Case?,
        min88: Boolean,
        picture: Boolean = false,
        sound: SoundStatus? = null,
        episodes: Boolean = false,
    ): DpRect {
        val ui = (status?.ui ?: connected(playing(cameraOn = picture, batteryPercent = 100).copy(nightAvailable = true, soundAvailable = true)))
            .let { if (episodes) it.copy(player = it.player?.copy(limitsEpisodes = true)) else it }
        val frame = if (picture) jpegBytes() else null
        setContent { Box(Modifier.size(w.dp, h.dp).testTag("root")) { MainScreen(ui, frame, {}, {}, sound = sound) } }
        if (picture) waitUntil(timeoutMillis = 5_000) { pictureShown() }
        val root = onNodeWithTag("root").getBoundsInRoot()
        val where = "${w}x$h status=$status picture=$picture sound=$sound episodes=$episodes"
        fun inside(b: DpRect, tag: String) =
            assertTrue(b.left >= root.left && b.top >= root.top && b.right <= root.right && b.bottom <= root.bottom, "$tag $b outside $root at $where")
        val heights = mutableListOf<Float>()
        for (tag in ALL_MAIN_TAGS) {
            val b = onNodeWithTag(tag).getBoundsInRoot()
            inside(b, tag)
            if (tag.startsWith("btn_")) {
                heights += b.height.value
                val floor = if (min88) 88.dp else 72.dp
                assertTrue(b.height >= floor, "$tag is ${b.height}, floor $floor at $where")
                if (picture && h > w) {
                    // Portrait: every row gives the picture what it can, exactly the floor.
                    assertTrue(b.height < 72.5.dp, "$tag is ${b.height} with a picture at $where")
                }
                // Landscape: the rows have their own column; the camera changes nothing there (see
                // withAPictureRowsGoToTheirFloorInPortraitOnlyAndNothingScrollsOnIphoneSizes).
            }
        }
        val top = onNodeWithTag("top_area").getBoundsInRoot()
        assertTrue(top.height >= 56.dp, "top area ${top.height} at $where")
        val progress = onNodeWithTag("progress").getBoundsInRoot()
        assertTrue(progress.top >= top.bottom, "the title and progress overlap the picture at $where")

        /** The text node can look "inside" while being clipped, so ask the layout itself. */
        fun assertShownInFull(tag: String, expected: String, box: DpRect) {
            val text = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(text.top >= box.top && text.bottom <= box.bottom && text.left >= box.left && text.right <= box.right, "$tag $text outside $box at $where")
            val layout = mutableListOf<TextLayoutResult>()
            onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout).also { check(it) }
            val result = layout.single()
            assertEquals(expected, result.layoutInput.text.text)
            assertTrue(!result.hasVisualOverflow, "$tag overflows at $where")
            assertTrue(!result.isLineEllipsized(result.lineCount - 1), "$tag ellipsized at $where")
            assertTrue(result.size.height <= (box.height.value * density.density).toInt() + 1, "$tag taller than its box at $where")
        }

        // The header's status word, connected or not, above the picture.
        val box = onNodeWithTag("status_box").getBoundsInRoot()
        inside(box, "status_box")
        assertTrue(box.bottom <= top.top, "status ${box} overlaps the picture ${top} at $where")
        assertShownInFull("status_line", status?.word ?: "Connected", box)
        if (sound != null) onNodeWithTag("btn_sound").assertExists()
        if (episodes && ui.status == ConnectionStatus.Connected) onNodeWithTag("btn_episodes").assertExists()
        // The keys on the picture: inside it, large enough, and none over another or over the message.
        val chips = listOf("btn_camera", "btn_night", "btn_sound", "btn_episodes")
        val there = (chips + "status_headline" + "status_detail")
            .filter { onAllNodesWithTag(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            .associateWith { onNodeWithTag(it, useUnmergedTree = true).getBoundsInRoot() }
        for (tag in chips) {
            val chip = there[tag] ?: continue
            assertTrue(chip.top >= top.top && chip.bottom <= top.bottom && chip.left >= top.left && chip.right <= top.right, "$tag $chip outside the picture area $top at $where")
            assertTrue(chip.height >= 44.dp && chip.width >= 44.dp, "$tag is $chip at $where")
            for ((otherTag, other) in there - tag) {
                val apart = chip.top >= other.bottom || chip.bottom <= other.top || chip.left >= other.right || chip.right <= other.left
                assertTrue(apart, "$tag $chip over $otherTag $other at $where")
            }
        }

        // The header: logo, name, battery and status side by side, none over another, all above the picture.
        val header = onNodeWithTag("header").getBoundsInRoot()
        inside(header, "header")
        assertTrue(header.bottom <= top.top, "the header $header overlaps the picture $top at $where")
        assertTrue(box.left >= header.left && box.right <= header.right + 0.5.dp, "status $box outside the header $header at $where")
        fun shown(tag: String) = onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        val nameShown = shown("brand_name")
        if (nameShown) assertShownInFull("brand_name", "Backseat", header)
        val percent = ui.player?.batteryPercent
        if (ui.status == ConnectionStatus.Connected && percent != null) {
            val battery = onNodeWithTag("player_battery").getBoundsInRoot()
            assertTrue(battery.left >= header.left && battery.right <= header.right && battery.top >= header.top && battery.bottom <= header.bottom, "battery $battery outside the header $header at $where")
            assertTrue(battery.right <= box.left, "battery $battery overlaps the status $box at $where")
            // The glyph never gives way: always there, at its full size.
            val glyph = onNodeWithTag("player_battery_glyph", useUnmergedTree = true).getBoundsInRoot()
            assertTrue(glyph.width >= 23.5.dp && glyph.left >= battery.left && glyph.right <= battery.right, "glyph $glyph cut short at $where")
            val numberShown = shown("player_battery_level")
            if (numberShown) assertShownInFull("player_battery_level", "$percent%", battery)
            if (nameShown) {
                val name = onNodeWithTag("brand_name", useUnmergedTree = true).getBoundsInRoot()
                assertTrue(name.right + 11.5.dp <= battery.left, "the name $name runs into the battery $battery at $where")
            }
            // The name gives way first: the number goes only once the name has gone.
            assertTrue(numberShown || !nameShown, "the battery's number gave way before the name at $where")
        } else {
            onNodeWithTag("player_battery").assertDoesNotExist()
        }
        if (status != null) {
            // Not connected: the message is in the picture area, in full, and every key stays below it.
            val message = onNodeWithTag("status_message").getBoundsInRoot()
            assertTrue(message.top >= top.top && message.bottom <= top.bottom && message.left >= top.left && message.right <= top.right, "message $message outside the picture area $top at $where")
            assertShownInFull("status_headline", status.headline, message)
            val detailShown = onAllNodesWithTag("status_detail", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            // Only for the Sound or the Limit key, and only where both do not fit.
            if ((sound != null || episodes) && w != 393 && !detailShown) return top
            if (status.detail != null) {
                assertShownInFull("status_detail", status.detail, message)
            } else {
                onNodeWithTag("status_detail", useUnmergedTree = true).assertDoesNotExist()
            }
            val below = onNodeWithTag(if (w > h) "btn_videos" else "btn_back10").getBoundsInRoot()
            assertTrue(top.bottom <= below.top, "the picture area ${top} overlaps the first button ${below} at $where")
        }
        if (picture) {
            val view = onNodeWithTag("camera_view", useUnmergedTree = true).getBoundsInRoot()
            assertTrue(view.left >= top.left - 0.5.dp && view.right <= top.right + 0.5.dp && view.top >= top.top - 0.5.dp && view.bottom <= top.bottom + 0.5.dp, "picture $view outside the top area $top at $where")
        }
        return top
    }

    @Test fun everyControlLiesFullyInsideTheWindowAndNeverScrollsOnIphoneSizes() = runComposeUiTest {
        for ((w, h, _) in iphoneSizes) {
            for (status in listOf(null) + statuses) {
                // 88 dp where the arithmetic gives it: 393x759 always, 375x647 without a status line.
                val min88 = (w == 393) || (w == 375 && status == null)
                assertMainLayout(w, h, status, min88)
            }
        }
    }

    @Test fun soundHasAPlaceOfItsOwnOnIphoneSizes() = runComposeUiTest {
        for ((w, h, _) in iphoneSizes) {
            for (picture in listOf(false, true)) assertMainLayout(w, h, null, min88 = false, picture = picture, sound = SoundStatus.Lost)
            for (status in statuses) assertMainLayout(w, h, status, min88 = false, sound = SoundStatus.Lost)
            for (sound in listOf(null, SoundStatus.Muted)) {
                for (picture in listOf(false, true)) assertMainLayout(w, h, null, min88 = false, picture = picture, sound = sound, episodes = true)
                for (status in statuses) assertMainLayout(w, h, status, min88 = false, sound = sound, episodes = true)
            }
        }
    }

    @Test fun withAPictureRowsGoToTheirFloorInPortraitOnlyAndNothingScrollsOnIphoneSizes() = runComposeUiTest {
        // A picture only comes with Connected (MainScreen ignores a frame otherwise), so there is no status line.
        val pictures = mutableMapOf<Int, Pair<Float, Float>>()
        val keys = ALL_MAIN_TAGS.filter { it.startsWith("btn_") }
        for ((w, h, _) in iphoneSizes) {
            // Landscape: every key as high as in the same window without the camera.
            var without = emptyList<androidx.compose.ui.unit.Dp>()
            if (w > h) {
                setContent { Box(Modifier.size(w.dp, h.dp)) { MainScreen(connected(playing(cameraOn = false)), null, {}, {}) } }
                without = keys.map { onNodeWithTag(it).getBoundsInRoot().height }
            }
            val top = assertMainLayout(w, h, status = null, min88 = false, picture = true)
            if (w > h) assertEquals(without, keys.map { onNodeWithTag(it).getBoundsInRoot().height }, "keys with a picture at ${w}x$h")
            // The 4:3 picture fitted into the top area.
            val pw = minOf(top.width.value, top.height.value * 4 / 3)
            pictures[w] = pw to pw * 3 / 4
        }
        val (_, portraitHeight) = pictures.getValue(393)
        assertTrue(portraitHeight >= 150f, "the picture is only $portraitHeight dp high at 393x759")
        // What the restyle's header, title line and cards leave (before it: 279, 201, 167 and 203 dp).
        assertEquals(252f, portraitHeight, 0.5f) // 393x759: 336 x 252 dp
        assertEquals(167f, pictures.getValue(734).second, 0.5f) // 734x372: 223 x 167 dp
        assertEquals(140f, pictures.getValue(375).second, 0.5f) // 375x647: 187 x 140 dp
        assertEquals(170f, pictures.getValue(667).second, 1f) // 667x375: 227 x 170 dp
    }

    @Test fun rowsFollowCameraOnNotTheFramesSoTheyNeverJumpUnderAFinger() = runComposeUiTest {
        for ((w, h, _) in iphoneSizes) {
            var frame by mutableStateOf<ByteArray?>(null)
            setContent { Box(Modifier.size(w.dp, h.dp)) { MainScreen(connected(playing(cameraOn = true)), frame, {}, {}) } }
            val rows = listOf("btn_back10", "btn_vol_up", "btn_sleep", "btn_videos")
            val before = rows.map { onNodeWithTag(it).getBoundsInRoot() }
            if (h > w) assertTrue(before[0].height < 72.5.dp, "camera on, no frame yet: already at the floor at ${w}x$h")
            frame = jpegBytes()
            waitUntil(timeoutMillis = 5_000) { pictureShown() }
            assertEquals(before, rows.map { onNodeWithTag(it).getBoundsInRoot() }, "a frame arrived at ${w}x$h")
            frame = null // a stall: the 3 s expiry
            waitForIdle()
            assertTrue(!pictureShown())
            assertEquals(before, rows.map { onNodeWithTag(it).getBoundsInRoot() }, "frames stopped at ${w}x$h")
        }
    }

    // The current video's thumbnail and title.

    private fun thumbs(fetch: suspend (String) -> ByteArray?) = Thumbs(fetch)

    private fun androidx.compose.ui.test.ComposeUiTest.thumbShown() =
        onAllNodesWithTag("top_thumb", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun thumbnailShownWithTheTitleWhenTheCameraIsOff() = runComposeUiTest {
        val calls = mutableListOf<String>()
        val t = thumbs { calls += it; jpegBytes(argb = 0xFFFF0000.toInt()) }
        setContent { Box(portrait) { MainScreen(connected(playing(videoId = "v1", title = "Farm animals 03")), null, {}, {}, t) } }
        val withoutThumb = onNodeWithTag("top_area").getBoundsInRoot()
        waitUntil(timeoutMillis = 5_000) { thumbShown() }
        onNodeWithText("Farm animals 03", useUnmergedTree = true).assertExists()
        assertTitleBelowThePicture() // under the picture now, not on a band over it
        assertEquals(Px.Red, onNodeWithTag("top_area").captureToImage().at(0.5f, 0.4f))
        assertEquals(listOf("v1"), calls)
        // The top area does not change size when the thumbnail comes in.
        assertEquals(withoutThumb, onNodeWithTag("top_area").getBoundsInRoot())
        t.close()
    }

    @Test fun titleAloneWhenThereIsNoThumbnail() = runComposeUiTest {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val t = thumbs { calls.incrementAndGet(); null }
        setContent { Box(portrait) { MainScreen(connected(playing(title = "Farm animals 03")), null, {}, {}, t) } }
        waitUntil(timeoutMillis = 5_000) { calls.get() == 1 }
        waitForIdle()
        assertTrue(!thumbShown())
        onNodeWithTag("top_title_band", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Farm animals 03").assertExists()
        t.close()
    }

    @Test fun nothingPlayingShowsNothingPlaying() = runComposeUiTest {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val t = thumbs { calls.incrementAndGet(); jpegBytes() }
        setContent { Box(portrait) { MainScreen(connected(playing(videoId = null, title = null)), null, {}, {}, t) } }
        onNodeWithText("Nothing playing").assertExists()
        waitForIdle()
        assertTrue(!thumbShown())
        assertEquals(0, calls.get())
        t.close()
    }

    @Test fun aNewVideoSwapsTheThumbnailAndNeverShowsTheOldOneUnderTheNewTitle() = runComposeUiTest {
        val second = kotlinx.coroutines.CompletableDeferred<Unit>()
        val t = thumbs { id ->
            if (id == "v2") second.await()
            jpegBytes(argb = if (id == "v1") 0xFFFF0000.toInt() else 0xFF0000FF.toInt())
        }
        var ui by mutableStateOf(connected(playing(videoId = "v1", title = "First")))
        setContent { Box(portrait) { MainScreen(ui, null, {}, {}, t) } }
        waitUntil(timeoutMillis = 5_000) { thumbShown() }
        assertEquals(Px.Red, onNodeWithTag("top_area").captureToImage().at(0.5f, 0.4f))
        ui = connected(playing(videoId = "v2", title = "Second"))
        waitForIdle()
        // The new title alone while its thumbnail loads.
        assertTrue(!thumbShown())
        onNodeWithText("Second").assertExists()
        second.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { thumbShown() }
        assertEquals(Px.Blue, onNodeWithTag("top_area").captureToImage().at(0.5f, 0.4f))
        onNodeWithText("Second", useUnmergedTree = true).assertExists()
        t.close()
    }

    @Test fun cameraOnShowsThumbnailAndTitleUntilTheFirstFrameThenThePicture() = runComposeUiTest {
        val t = thumbs { jpegBytes(argb = 0xFFFF0000.toInt()) }
        var frame by mutableStateOf<ByteArray?>(null)
        setContent { Box(portrait) { MainScreen(connected(playing(cameraOn = true, title = "Farm animals 03")), frame, {}, {}, t) } }
        waitUntil(timeoutMillis = 5_000) { thumbShown() }
        onNodeWithText("Farm animals 03", useUnmergedTree = true).assertExists()
        assertTrue(!pictureShown())
        frame = jpegBytes(argb = 0xFF0000FF.toInt())
        waitUntil(timeoutMillis = 5_000) { pictureShown() }
        assertTrue(!thumbShown())
        onNodeWithText("Farm animals 03", useUnmergedTree = true).assertExists()
        assertTitleBelowThePicture() // the title stays, under the picture
        assertEquals(Px.Blue, onNodeWithTag("top_area").captureToImage().at(0.5f, 0.5f))
        t.close()
    }

    @Test fun aTapOnTheThumbnailTurnsTheCameraOn() = runComposeUiTest {
        val sent = mutableListOf<Command>()
        val t = thumbs { jpegBytes() }
        setContent { Box(portrait) { MainScreen(connected(), null, { sent += it }, {}, t) } }
        waitUntil(timeoutMillis = 5_000) { thumbShown() }
        onNodeWithTag("top_thumb", useUnmergedTree = true).performClick()
        assertEquals(listOf<Command>(Command.SetCamera(true)), sent)
        t.close()
    }

    @Test fun withAThumbnailNothingScrollsOnIphoneSizes() = runComposeUiTest {
        val t = thumbs { jpegBytes() }
        for ((w, h, _) in iphoneSizes) for (cameraOn in listOf(false, true)) {
            setContent { Box(Modifier.size(w.dp, h.dp).testTag("root")) { MainScreen(connected(playing(cameraOn = cameraOn)), null, {}, {}, t) } }
            waitUntil(timeoutMillis = 5_000) { thumbShown() }
            val root = onNodeWithTag("root").getBoundsInRoot()
            val top = onNodeWithTag("top_area").getBoundsInRoot()
            for (tag in ALL_MAIN_TAGS + "top_thumb" + "video_title") {
                val b = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
                assertTrue(b.top >= root.top && b.bottom <= root.bottom + 0.5.dp && b.left >= root.left && b.right <= root.right + 0.5.dp, "$tag $b outside at ${w}x$h")
            }
            val title = onNodeWithTag("video_title", useUnmergedTree = true).getBoundsInRoot()
            assertTrue(title.top >= top.bottom, "title $title over the top area $top at ${w}x$h")
        }
        t.close()
    }

    @Test fun statusTextIsShownInFullAtEveryWidthFrom320() = runComposeUiTest {
        for (w in listOf(320, 360, 393, 430)) for (status in listOf(null) + statuses) assertMainLayout(w, 700, status, min88 = false)
    }

    @Test fun theBatteryMovesNothingButTheHeadersOwnParts() = runComposeUiTest {
        // The same window with the level unknown and with the widest battery: the picture, the title and
        // every key stay exactly where they were, so the header did not grow.
        val sizes = iphoneSizes.map { (w, h, _) -> w to h } + listOf(320 to 700, 360 to 700, 430 to 700, 390 to 844, 844 to 390)
        val tags = ALL_MAIN_TAGS + "header" + "status_box"
        for ((w, h) in sizes) for (transport in Transport.entries) {
            fun bounds(percent: Int?): List<DpRect> {
                val ui = connected(playing(batteryPercent = percent, charging = percent != null)).copy(transport = transport)
                setContent { Box(Modifier.size(w.dp, h.dp)) { MainScreen(ui, null, {}, {}) } }
                return tags.map { onNodeWithTag(it).getBoundsInRoot() }
            }
            val without = bounds(null)
            onNodeWithTag("brand_name", useUnmergedTree = true).assertExists() // the name is there without a battery
            assertEquals(without, bounds(100), "the battery moved something at ${w}x$h over $transport")
        }
    }

    @Test fun whereRoomRunsOutTheNameGivesWayFirst() = runComposeUiTest {
        val bluetooth100 = connected(playing(batteryPercent = 100)).copy(transport = Transport.Bluetooth)
        fun header(w: Int, h: Int): Pair<androidx.compose.ui.unit.Dp?, Boolean> {
            setContent { Box(Modifier.size(w.dp, h.dp)) { MainScreen(bluetooth100, null, {}, {}) } }
            val name = onAllNodesWithTag("brand_name", useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let {
                onNodeWithTag("brand_name", useUnmergedTree = true).getBoundsInRoot().width
            }
            val number = onAllNodesWithTag("player_battery_level", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            onNodeWithTag("player_battery_glyph", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("status_line").assertTextEquals("Bluetooth")
            return name to number
        }
        val (full, _) = header(393, 759)
        // 320 dp: the name shrinks to keep the number.
        val (narrow, number320) = header(320, 700)
        assertTrue(number320, "the number gave way at 320 dp")
        assertTrue(narrow != null && narrow < full!!, "the name did not shrink at 320 dp: $narrow, $full in full")
        // Landscape, where the header has the left column only: no room for the name at all, the number stays.
        val (landscape, numberLandscape) = header(667, 375)
        assertEquals(null, landscape)
        assertTrue(numberLandscape, "the number gave way at 667x375")
        // Narrower than any phone: the glyph and the word alone.
        val (tiny, numberTiny) = header(200, 700)
        assertEquals(null, tiny)
        assertTrue(!numberTiny, "the number stayed at 200 dp")
    }

    @Test fun onAPhoneEverythingInTheHeaderFits() = runComposeUiTest {
        // From 360 dp wide the name, the battery's number and the longest word connected all fit, in portrait.
        for (w in listOf(360, 393, 430)) {
            setContent {
                Box(Modifier.size(w.dp, 759.dp)) {
                    MainScreen(connected(playing(batteryPercent = 100, charging = true)).copy(transport = Transport.Bluetooth), null, {}, {})
                }
            }
            onNodeWithTag("brand_name", useUnmergedTree = true).assertTextEquals("Backseat")
            onNodeWithTag("player_battery_level", useUnmergedTree = true).assertTextEquals("100%")
            onNodeWithTag("status_line").assertTextEquals("Bluetooth")
        }
    }

    @Test fun aVerticalSwipeStartingOnAButtonMovesNothing() = runComposeUiTest {
        for ((w, h, _) in iphoneSizes) for (picture in listOf(false, true)) {
            setContent {
                Box(Modifier.size(w.dp, h.dp)) {
                    MainScreen(connected(playing(cameraOn = picture)), if (picture) jpegBytes() else null, {}, {})
                }
            }
            if (picture) waitUntil(timeoutMillis = 5_000) { pictureShown() }
            for (tag in listOf("btn_vol_up", "btn_prev", "btn_videos")) {
                val before = onNodeWithTag(tag).getBoundsInRoot()
                onNodeWithTag(tag).performTouchInput { swipeUp() }
                onNodeWithTag(tag).performTouchInput { swipeDown() }
                assertEquals(before, onNodeWithTag(tag).getBoundsInRoot(), "$tag moved at ${w}x$h picture=$picture")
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
