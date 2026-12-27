package app.backseat.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.backseat.remote.videos.PhoneVideo
import app.backseat.remote.videos.SyncStatus
import app.backseat.remote.videos.SyncWait
import app.backseat.remote.videos.PhoneVideos
import app.backseat.remote.videos.PlayerVideo
import kotlinx.coroutines.flow.StateFlow

/** Plays a video of this phone, full screen, with the system's own player. */
fun interface VideoPlayer {
    fun play(path: String)
}

/** Lets the parent pick videos on this phone; the picked ones are copied in ([PhoneVideos.take]). */
interface VideoAdder {
    fun fromPhotos()
    fun fromFiles()

    /** How the last pick stands. */
    val status: StateFlow<AddStatus>
}

sealed interface AddStatus {
    data object Idle : AddStatus

    /** [left] more to take in; from iCloud that can take a while. */
    data class Adding(val left: Int) : AddStatus

    /** [count] of the last pick could not be taken in. */
    data class Failed(val count: Int) : AddStatus
}

private val ROW_MIN_HEIGHT = 76.dp
private val SMALL_KEY = 48.dp

/** Which phone's videos the Videos screen shows. */
@Composable
internal fun VideoPlaces(onPhone: Boolean, onSelect: (onPhone: Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((tag, name, here) in listOf(Triple("place_player", "On the player", false), Triple("place_phone", "On this phone", true))) {
            BigButton(
                tag, Modifier.weight(1f).height(SMALL_KEY + KEY_EDGE).semantics { selected = here == onPhone },
                on = here == onPhone, radius = 16.dp, onClick = { if (here != onPhone) onSelect(here) },
            ) { Label(name, it, 17f, FontWeight.SemiBold, minSize = 13f) }
        }
    }
}

/** The videos on this phone, which need no player and no connection, and how their copying stands. */
@Composable
internal fun PhoneVideosScreen(
    videos: List<PhoneVideo>?,
    status: SyncStatus,
    thumbs: Thumbs,
    onPlay: (PhoneVideo) -> Unit,
    onRemove: (PhoneVideo) -> Unit,
    onSync: (Boolean) -> Unit,
    onCopyNow: () -> Unit,
    onBackButton: () -> Unit,
    adder: VideoAdder? = null,
    /** The player's videos that are not here, to choose which of them are copied. */
    playerOnly: List<PlayerVideo> = emptyList(),
    /** The pictures of [playerOnly], by the player's own ids. */
    playerThumbs: Thumbs = thumbs,
    onSkip: (marks: List<String>, skip: Boolean) -> Unit = { _, _ -> },
    /** The switch to the player's videos, while there is a player to switch to. */
    places: (@Composable () -> Unit)? = null,
) {
    val c = colors
    /** The video whose removal is being confirmed, in its own row. */
    var removing by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().background(c.ground).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        VideosHeader(onBackButton)
        // Outside the list: it comes and goes with the connection, and put in above a list being looked at it would be scrolled out of sight.
        places?.invoke()
        LazyColumn(Modifier.fillMaxSize().testTag("phone_videos"), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
            item(key = "sync") { SyncCard(status, onSync, onCopyNow) }
            if (adder != null) item(key = "add") { AddKeys(adder) }
            if (videos != null && videos.isEmpty()) {
                item(key = "empty") {
                    Label("No videos on this phone yet.", c.muted, 20f, FontWeight.SemiBold, modifier = Modifier.fillMaxWidth().padding(24.dp).testTag("phone_empty"))
                }
            }
            videos.orEmpty().groupBy { it.folder }.forEach { (folder, inFolder) ->
                if (folder.isNotEmpty()) {
                    item(key = "folder_$folder") {
                        BasicText(folder, Modifier.fillMaxWidth().padding(top = 8.dp), style = textStyle(17f, FontWeight.SemiBold, c.muted))
                    }
                }
                items(inFolder, key = { "video_${it.path}" }) { video ->
                    if (removing == video.path) {
                        RemoveRow(video, onKeep = { removing = null }) {
                            removing = null
                            onRemove(video)
                        }
                    } else {
                        PhoneVideoRow(video, thumbs, onPlay = { onPlay(video) }, onRemove = { removing = video.path })
                    }
                }
            }
            if (playerOnly.isNotEmpty()) {
                item(key = "player_only") {
                    Column(Modifier.fillMaxWidth().padding(top = 16.dp).testTag("player_only"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        BasicText("Only on the player", style = textStyle(20f, FontWeight.Bold))
                        BasicText("Tap a video to choose whether it is copied to this phone.", style = textStyle(15f, FontWeight.Medium, c.muted))
                    }
                }
                playerOnly.groupBy { it.folder }.forEach { (folder, inFolder) ->
                    if (inFolder.size > 1 || folder.isNotEmpty()) item(key = "player_folder_$folder") { PlayerFolder(folder, inFolder, onSkip) }
                    items(inFolder, key = { "player_${it.mark}" }) { video -> PlayerOnlyRow(video, playerThumbs) { onSkip(listOf(video.mark), !video.skipped) } }
                }
            }
        }
    }
}

@Composable
private fun AddKeys(adder: VideoAdder) {
    val c = colors
    val status by adder.status.collectAsState()
    val adding = status is AddStatus.Adding
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallKey("add_photos", "Add from Photos", enabled = !adding, kind = KeyKind.Plain, onClick = adder::fromPhotos)
            SmallKey("add_files", "Add from Files", enabled = !adding, kind = KeyKind.Plain, onClick = adder::fromFiles)
        }
        val (text, warns) = when (val s = status) {
            AddStatus.Idle -> null to false
            is AddStatus.Adding -> (if (s.left == 1) "Adding 1 video…" else "Adding ${s.left} videos…") to false
            is AddStatus.Failed -> (if (s.count == 1) "1 video could not be added." else "${s.count} videos could not be added.") to true
        }
        if (text != null) BasicText(text, Modifier.padding(horizontal = 4.dp).testTag("add_line"), style = textStyle(16f, FontWeight.SemiBold, if (warns) c.warn else c.muted))
    }
}

@Composable
private fun PhoneVideoRow(video: PhoneVideo, thumbs: Thumbs, onPlay: () -> Unit, onRemove: () -> Unit) {
    val c = colors
    val image = if (video.playable) rememberThumb(thumbs, video.path) else null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BigButton(
            "phone_video_${video.name}", Modifier.weight(1f).heightIn(min = ROW_MIN_HEIGHT),
            enabled = video.playable, radius = 20.dp, edgeHeight = 3.dp, onClick = onPlay,
        ) { ink ->
            Row(
                Modifier.fillMaxWidth().padding(10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Thumb(image, 100.dp, 56.dp, video.path, video.playable)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BasicText(video.title, style = textStyle(18f, FontWeight.SemiBold, ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sub = if (video.playable) formatTime(video.durationMs) else "Can’t play on this phone"
                    BasicText(sub, style = textStyle(15f, FontWeight.Medium, if (video.playable) c.muted else ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        BigButton("remove_${video.name}", Modifier.size(width = SMALL_KEY, height = SMALL_KEY + KEY_EDGE), "Remove ${video.title} from this phone", radius = 16.dp, onClick = onRemove) {
            GlyphIcon(Glyph.Cross, it, 22.dp)
        }
    }
}

/** A folder of the player's, with one key for all in it: it turns them all off, or on again once none is on. */
@Composable
private fun PlayerFolder(folder: String, videos: List<PlayerVideo>, onSkip: (List<String>, Boolean) -> Unit) {
    val c = colors
    val someWanted = videos.any { !it.skipped }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BasicText(
            folder.ifEmpty { "Movies" }, Modifier.weight(1f), style = textStyle(17f, FontWeight.SemiBold, c.muted), maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        BigButton("skip_folder_$folder", Modifier.size(width = 112.dp, height = SMALL_KEY + KEY_EDGE), radius = 16.dp, onClick = { onSkip(videos.map { it.mark }, someWanted) }) {
            Label(if (someWanted) "Copy none" else "Copy all", it, 16f, FontWeight.SemiBold, minSize = 13f)
        }
    }
}

@Composable
private fun PlayerOnlyRow(video: PlayerVideo, thumbs: Thumbs, onToggle: () -> Unit) {
    val c = colors
    val image = rememberThumb(thumbs, video.id)
    val fate = if (video.skipped) "stays on the player" else "to be copied"
    BigButton(
        "player_video_${video.name}", Modifier.fillMaxWidth().heightIn(min = ROW_MIN_HEIGHT).semantics { selected = !video.skipped },
        radius = 20.dp, edgeHeight = 3.dp, onClick = onToggle,
    ) { ink ->
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Thumb(image, 100.dp, 56.dp, video.id, playable = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(video.title, style = textStyle(18f, FontWeight.SemiBold, if (video.skipped) c.muted else ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                BasicText("${formatBytes(video.bytes)}, $fate", style = textStyle(15f, FontWeight.Medium, c.muted), maxLines = 2)
            }
            // A box to tick: filled with a tick while the video is wanted.
            Box(
                // The meter's "off" colour: the track is the row's own colour in dark, and the empty box would vanish.
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(if (video.skipped) c.segOff else c.onBg).testTag("wanted_${video.name}"),
                contentAlignment = Alignment.Center,
            ) { if (!video.skipped) GlyphIcon(Glyph.Check, c.onFg, 20.dp) }
        }
    }
}

@Composable
private fun RemoveRow(video: PhoneVideo, onKeep: () -> Unit, onRemove: () -> Unit) {
    val c = colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText("Remove “${video.title}” from this phone?", style = textStyle(18f, FontWeight.SemiBold))
        BasicText("It will not be copied here again. If the player has it, it stays there.", style = textStyle(15f, FontWeight.Medium, c.muted))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallKey("remove_yes", "Remove", onClick = onRemove)
            SmallKey("remove_no", "Keep", onClick = onKeep)
        }
    }
}

/** One of the keys side by side at the foot of a card; they share its width. */
@Composable
private fun RowScope.SmallKey(tag: String, text: String, enabled: Boolean = true, kind: KeyKind = KeyKind.OnCard, onClick: () -> Unit) {
    BigButton(tag, Modifier.weight(1f).height(SMALL_KEY + KEY_EDGE), enabled = enabled, kind = kind, radius = 16.dp, onClick = onClick) {
        Label(text, it, 17f, FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp), minSize = 13f)
    }
}

/** What the card says: a line, what it means, and at most one thing to do about it next to turning copying off. */
internal data class SyncWords(val line: String, val detail: String? = null, val warns: Boolean = false)

internal fun syncWords(status: SyncStatus): SyncWords = when (status) {
    SyncStatus.Off -> SyncWords("Not copying between the phones", "The videos already on them stay.")
    is SyncStatus.Ask -> SyncWords(
        "Keep the same videos on both phones?",
        listOfNotNull(
            status.count.takeIf { it > 0 }?.let { "${videos(it)} (${formatBytes(status.bytes)}) would be copied to this phone." },
            status.toPlayer.takeIf { it > 0 }?.let { "${videos(it)} (${formatBytes(status.bytesToPlayer)}) would be copied to the player." },
            "New ones will then be copied by themselves.",
        ).joinToString(" "),
    )
    SyncStatus.Looking -> SyncWords("Comparing the phones’ videos…")
    is SyncStatus.Copying -> SyncWords(
        "Copying ${status.number} of ${status.of} ${if (status.toPlayer) "to the player" else "to this phone"}",
        "${formatBytes(status.copied)} of ${formatBytes(status.bytes)}. Keep Backseat Remote open.",
    )
    is SyncStatus.Same -> when (status.skipped) {
        0 -> SyncWords("Both phones have the same videos")
        1 -> SyncWords("All copied, but for 1 video", "You chose to leave it on the player.")
        else -> SyncWords("All copied, but for ${status.skipped} videos", "You chose to leave them on the player.")
    }
    is SyncStatus.NoRoom -> SyncWords(
        if (status.onPlayer) "The player is full" else "This phone is full", "Free ${formatBytes(status.missing)} more on it to copy the next video.", warns = true,
    )
    SyncStatus.Trouble -> SyncWords("Some videos could not be copied", "Backseat keeps trying while the phones are connected.", warns = true)
    is SyncStatus.Waiting -> when (status.why) {
        SyncWait.NoWifi -> SyncWords("New videos are copied over Wi-Fi", "When both phones are on the same Wi-Fi and this app is open.")
        SyncWait.OldPlayer -> SyncWords("Update Backseat on the player", "This one cannot share videos.", warns = true)
        SyncWait.Busy -> SyncWords("Copying waits", "It goes on when nothing plays and Sleep, the camera and Sound are off.")
        SyncWait.Hotspot -> SyncWords("Copying waits on the hotspot", "It uses no mobile data, but both phones’ batteries.")
        SyncWait.PlayerBattery -> SyncWords("Copying waits", "The player’s battery is low. Plug it in.")
        SyncWait.PhoneBattery -> SyncWords("Copying waits", "This phone’s battery is low. Plug it in.")
    }
}

@Composable
private fun SyncCard(status: SyncStatus, onSync: (Boolean) -> Unit, onCopyNow: () -> Unit) {
    val c = colors
    val words = syncWords(status)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card).padding(14.dp).testTag("sync_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(words.line, Modifier.testTag("sync_line"), style = textStyle(18f, FontWeight.SemiBold, if (words.warns) c.warn else c.ink))
        if (status is SyncStatus.Copying) {
            val done = if (status.bytes > 0) (status.copied.toFloat() / status.bytes).coerceIn(0f, 1f) else 0f
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(c.segOff, cornerRadius = r)
                drawRoundRect(c.segOn, size = Size(size.width * done, size.height), cornerRadius = r)
            }
        }
        if (words.detail != null) BasicText(words.detail, Modifier.testTag("sync_detail"), style = textStyle(15f, FontWeight.Medium, c.muted))
        Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                status == SyncStatus.Off -> SmallKey("sync_on", "Copy videos") { onSync(true) }
                status is SyncStatus.Ask -> {
                    SmallKey("sync_on", "Copy") { onSync(true) }
                    SmallKey("sync_off", "Not now") { onSync(false) }
                }
                else -> {
                    if (status == SyncStatus.Waiting(SyncWait.Hotspot)) SmallKey("sync_now", "Copy now", onClick = onCopyNow)
                    SmallKey("sync_off", "Turn off") { onSync(false) }
                }
            }
        }
    }
}

private fun videos(count: Int) = if (count == 1) "1 video" else "$count videos"

/** 950 MB, 3.2 GB: in thousands, as phones count their storage; never "0 MB". */
internal fun formatBytes(bytes: Long): String {
    val mb = (bytes + 500_000) / 1_000_000
    if (mb < 1_000) return "${maxOf(1, mb)} MB"
    val tenths = (bytes + 50_000_000) / 100_000_000
    return "${tenths / 10}.${tenths % 10} GB"
}
