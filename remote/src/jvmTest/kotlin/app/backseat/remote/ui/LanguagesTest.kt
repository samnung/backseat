package app.backseat.remote.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.backseat.protocol.NasPlace
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasShow
import app.backseat.protocol.NasStatus
import app.backseat.protocol.NasWait
import app.backseat.remote.nas.NasUi
import app.backseat.remote.CodeNote
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.SoundStatus
import app.backseat.remote.Transport
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.LocalResourceReader
import org.jetbrains.compose.resources.ResourceReader
import java.util.Locale
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every screen of the remote in every language: no text cut off or shortened, no key over another. */
@OptIn(ExperimentalTestApi::class, ExperimentalResourceApi::class)
class LanguagesTest {
    private val before = Locale.getDefault()

    @AfterTest fun restore() {
        Locale.setDefault(before)
        forgetTexts()
    }

    /** The library keeps the texts it has read, by the place it read them from; the long language comes from the English ones' place. */
    private fun forgetTexts() {
        val kept = Class.forName("org.jetbrains.compose.resources.StringResourcesUtilsKt").getDeclaredField("stringItemsCache").apply { isAccessible = true }.get(null)
        val texts = kept.javaClass.getDeclaredField("cache").apply { isAccessible = true }.get(kept)
        (texts as MutableMap<*, *>).clear()
    }

    /** English, each text 40 % longer: room for a language nobody has written yet. */
    private class Longer(private val real: ResourceReader) : ResourceReader by real {
        override suspend fun readPart(path: String, offset: Long, size: Long): ByteArray {
            val record = real.readPart(path, offset, size).decodeToString()
            val fields = record.split('|')
            if (!path.endsWith(".cvr") || fields.size != 3) return record.encodeToByteArray()
            val texts = if (fields[0] == "plurals") {
                fields[2].split(',').joinToString(",") { it.substringBefore(':') + ":" + longer(it.substringAfter(':')) }
            } else {
                longer(fields[2])
            }
            return "${fields[0]}|${fields[1]}|$texts".encodeToByteArray()
        }

        private fun longer(encoded: String): String {
            val text = Base64.decode(encoded.trim()).decodeToString()
            // Its own letters again, words of its own length: a long word stays one that cannot be broken.
            val more = text.replace(Regex("%\\d\\$[ds]"), "").filter { it.isLetter() || it == ' ' }.trim()
            return Base64.encode((text + more.take((text.length * 2 + 4) / 5)).encodeToByteArray())
        }
    }

    private class Shown(val what: String, val content: @Composable () -> Unit)

    private val sizes = listOf(393 to 759, 375 to 647, 734 to 372, 667 to 375)

    private fun screens(): List<Shown> {
        val player = playing(batteryPercent = 100, charging = true).copy(soundAvailable = true, nightAvailable = true, limitsEpisodes = true)
        val adder = object : VideoAdder {
            override val status = MutableStateFlow<AddStatus>(AddStatus.Adding(5))
            override fun fromPhotos() {}
            override fun fromFiles() {}
        }
        val main = buildList<Pair<RemoteUiState, SoundStatus?>> {
            for (sound in SoundStatus.entries) add(connected(player.copy(episodesLeft = 2)) to sound)
            add(connected(player.copy(cameraOn = true, locked = true, sleeping = true)) to SoundStatus.Muted)
            add(connected(playing(videoId = null, title = null, locked = true).copy(limitsEpisodes = true, episodesOver = true)) to SoundStatus.Off)
            add(connected(player).copy(transport = Transport.Bluetooth) to null)
            for (status in listOf(ConnectionStatus.Searching, ConnectionStatus.NotConnected, ConnectionStatus.VersionMismatch)) add(RemoteUiState(status) to null)
            for (hint in listOf(PairingHint.PairThisPhone, PairingHint.Pairing)) add(RemoteUiState(ConnectionStatus.NotConnected, pairing = hint) to null)
            for (note in CodeNote.entries) add(RemoteUiState(ConnectionStatus.NotConnected, pairing = PairingHint.EnterCode, codeNote = note) to null)
        }.map { (ui, sound) -> Shown("main ${ui.status} ${ui.transport} ${ui.pairing} ${ui.codeNote} $sound") { MainScreen(ui, null, {}, {}, sound = sound, ownVideos = true) } }
        val here = listOf(phoneVideo("a.mp4"), phoneVideo("b.mkv", playable = false))
        val there = listOf(playerVideo("c.mp4", "F"), playerVideo("d.mp4", "F", skipped = true))
        val phone = everySyncStatus.map { status ->
            Shown("phone $status") {
                PhoneVideosScreen(here, status, Thumbs({ null }), {}, {}, {}, {}, {}, adder, playerOnly = there) { VideoPlaces(true) {} }
            }
        }
        val videos = Shown("videos") { VideosScreen(connected(player, library("A" to listOf(video("v1"), video("x", playable = false)))), { null }, {}, {}) }
        val shows = listOf(NasShow("Krtek", 49, 3_100_000_000, 0, 49, true), NasShow("Bluey", 152, 48_400_000_000, 20_000_000_000, 114, true), NasShow("Pat a Mat", 1, 700_000_000, 700_000_000), NasShow("New"), NasShow("Empty", 0))
        val nas = buildList {
            val signedIn = NasStatus("192.168.100.200", "video", "TV", shows, roomBytes = 12_300_000_000, fetching = "Bluey", file = "A quite long name of an episode, the one with the balloon.mp4", fetchedBytes = 5, fetchingBytes = 10)
            add("asking" to NasUi())
            add("lost" to NasUi(signedIn, lost = true))
            add("looking for one" to NasUi(NasStatus()))
            add("none found" to NasUi(NasStatus(), places = emptyList(), signingIn = true))
            for (problem in NasProblem.entries) add("$problem" to NasUi(NasStatus(), places = listOf(NasPlace("DiskStation", "192.168.100.200")), problem = problem))
            add("folders" to NasUi(signedIn, at = "TV/Kids", folders = listOf("Krtek", "Bluey")))
            add("no folders" to NasUi(signedIn, at = "", folders = emptyList()))
            add("fetching" to NasUi(signedIn))
            for (wait in NasWait.entries) add("waits $wait" to NasUi(signedIn.copy(fetching = null, wait = wait)))
            for (problem in NasProblem.entries) add("signed in $problem" to NasUi(signedIn.copy(problem = problem)))
            add("full" to NasUi(signedIn.copy(fetching = null, missingBytes = 12_300_000_000)))
            add("done" to NasUi(signedIn.copy(fetching = null, shows = shows.take(1))))
            add("soon" to NasUi(signedIn.copy(fetching = null)))
            add("none wanted" to NasUi(signedIn.copy(fetching = null, shows = shows.drop(2))))
            add("no shows" to NasUi(signedIn.copy(fetching = null, shows = emptyList())))
            add("away" to NasUi(signedIn.copy(fetching = null, shows = emptyList(), wait = NasWait.NoWifi)))
            add("reading" to NasUi(signedIn.copy(looking = true)))
        }.map { (what, ui) -> Shown("nas $what") { NasScreen(ui, NoNasActions) {} } }
        val withNas = Shown("videos with nas") { VideosScreen(connected(player, library("A" to listOf(video("v1")))), { null }, {}, {}, onNas = {}) }
        return main + phone + videos + withNas + nas
    }

    /** All of them are told at the end: a word that is too long mostly is so in more than one place. */
    private val problems = mutableListOf<String>()

    /** Titles come from the parents' own files, and may be cut. */
    private val ownNames = setOf("video_title", "nas_name", "nas_file")

    private fun ComposeUiTest.lookForCutTexts(where: String) {
        val texts = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(texts.size > (if (", nas " in where) 1 else 5), "no texts at $where")
        for (node in texts) {
            if (node.config.getOrNull(SemanticsProperties.TestTag) in ownNames) continue
            val result = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
            // Not `hasVisualOverflow`: it counts the fraction of a pixel that rounding takes from nearly every text.
            val lines = 0 until result.lineCount
            val cut = lines.any(result::isLineEllipsized) || result.multiParagraph.didExceedMaxLines ||
                lines.any { result.getLineRight(it) - result.getLineLeft(it) > result.size.width + 1 } ||
                node.boundsInRoot.width < node.size.width - 1 && node.boundsInRoot.width > 0 // clipped by what is around it
            if (cut) problems += "\"${result.layoutInput.text}\" is cut at $where"
        }
    }

    private fun ComposeUiTest.lookForKeysOverOthers(where: String) {
        val keys = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes().filter { it.tag != "top_area" }
        for ((n, a) in keys.withIndex()) for (b in keys.drop(n + 1)) {
            val apart = a.boundsInRoot.intersect(b.boundsInRoot).let { it.width <= 0.5f || it.height <= 0.5f }
            if (!apart) problems += "${a.tag} over ${b.tag} at $where"
        }
        val picture = keys.filter { it.tag in setOf("btn_camera", "btn_night", "btn_sound", "btn_episodes") }
        if (picture.isEmpty() || onAllNodesWithTag("top_area").fetchSemanticsNodes().isEmpty()) return
        val area = onNodeWithTag("top_area").fetchSemanticsNode().boundsInRoot
        for (key in picture) if (key.boundsInRoot.left < area.left || key.boundsInRoot.right > area.right) problems += "${key.tag} outside the picture at $where"
    }

    private val SemanticsNode.tag get() = config.getOrNull(SemanticsProperties.TestTag)

    private fun ComposeUiTest.assertEveryScreen(language: String, long: Boolean = false) {
        Locale.setDefault(Locale.forLanguageTag(language))
        forgetTexts()
        for ((w, h) in sizes) for (screen in screens()) {
            setContent {
                val reader = LocalResourceReader.current
                CompositionLocalProvider(LocalResourceReader provides if (long) Longer(reader) else reader) { Box(Modifier.size(w.dp, h.dp)) { screen.content() } }
            }
            waitForIdle()
            val where = "${if (long) "long " else ""}$language ${w}x$h, ${screen.what}"
            lookForCutTexts(where)
            lookForKeysOverOthers(where)
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n", "${problems.size} problems\n"))
    }

    @Test fun english() = runComposeUiTest { assertEveryScreen("en") }
    @Test fun czech() = runComposeUiTest { assertEveryScreen("cs") }
    @Test fun german() = runComposeUiTest { assertEveryScreen("de") }
    @Test fun french() = runComposeUiTest { assertEveryScreen("fr") }
    @Test fun spanish() = runComposeUiTest { assertEveryScreen("es") }
    @Test fun italian() = runComposeUiTest { assertEveryScreen("it") }
    @Test fun polish() = runComposeUiTest { assertEveryScreen("pl") }
    @Test fun portuguese() = runComposeUiTest { assertEveryScreen("pt-BR") }
    @Test fun oneMuchLongerThanEnglish() = runComposeUiTest { assertEveryScreen("en", long = true) }

    @Test fun thePhonesLanguageIsUsedAndEnglishForTheRest() = runComposeUiTest {
        val lock = { language: String ->
            Locale.setDefault(Locale.forLanguageTag(language))
            setContent { Box(Modifier.size(393.dp, 759.dp)) { MainScreen(connected(), null, {}, {}) } }
            onAllNodesWithTag("btn_lock").fetchSemanticsNodes().single().config[SemanticsProperties.ContentDescription].single()
        }
        assertEquals(
            listOf("Zámek vypnutý", "Sperre aus", "Sperre aus", "Bloqueio desativado", "Lock off", "Lock off"),
            listOf("cs-CZ", "de-DE", "de-AT", "pt-PT", "sv-SE", "en-GB").map(lock),
        )
    }
}

internal object NoNasActions : NasActions {
    override fun signIn(address: String, share: String, user: String, password: String) {}
    override fun look(path: String) {}
    override fun choose() {}
    override fun stopChoosing() {}
    override fun want(show: String, wanted: Boolean) {}
    override fun forget() {}
}
