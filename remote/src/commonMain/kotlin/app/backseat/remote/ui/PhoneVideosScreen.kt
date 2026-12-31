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

/** Plays a video of this phone, full screen, with the system's own player. */
fun interface VideoPlayer {
    fun play(path: String)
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
        LazyColumn(Modifier.fillMaxSize().testTag("phone_videos"), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
            if (places != null) item(key = "places") { places() }
            item(key = "sync") { SyncCard(status, onSync, onCopyNow) }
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
        }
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

@Composable
private fun RemoveRow(video: PhoneVideo, onKeep: () -> Unit, onRemove: () -> Unit) {
    val c = colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText("Remove “${video.title}” from this phone?", style = textStyle(18f, FontWeight.SemiBold))
        BasicText("If the player still has it, it will be copied again.", style = textStyle(15f, FontWeight.Medium, c.muted))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallKey("remove_yes", "Remove", onRemove)
            SmallKey("remove_no", "Keep", onKeep)
        }
    }
}

/** One of the keys side by side at the foot of a card; they share its width. */
@Composable
private fun RowScope.SmallKey(tag: String, text: String, onClick: () -> Unit) {
    BigButton(tag, Modifier.weight(1f).height(SMALL_KEY + KEY_EDGE), kind = KeyKind.OnCard, radius = 16.dp, onClick = onClick) {
        Label(text, it, 17f, FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp), minSize = 13f)
    }
}

/** What the card says: a line, what it means, and at most one thing to do about it next to turning copying off. */
internal data class SyncWords(val line: String, val detail: String? = null, val warns: Boolean = false)

internal fun syncWords(status: SyncStatus): SyncWords = when (status) {
    SyncStatus.Off -> SyncWords("Not copying from the player", "The videos already here stay.")
    is SyncStatus.Ask -> SyncWords(
        if (status.count == 1) "Copy 1 video (${formatBytes(status.bytes)}) from the player?" else "Copy ${status.count} videos (${formatBytes(status.bytes)}) from the player?",
        "New ones will then be copied by themselves.",
    )
    SyncStatus.Looking -> SyncWords("Looking at the player’s videos…")
    is SyncStatus.Copying -> SyncWords(
        "Copying ${status.number} of ${status.of}", "${formatBytes(status.copied)} of ${formatBytes(status.bytes)}. Keep Backseat Remote open.",
    )
    SyncStatus.Same -> SyncWords("This phone has all the player’s videos")
    is SyncStatus.NoRoom -> SyncWords("This phone is full", "Free ${formatBytes(status.missing)} more to copy the next video.", warns = true)
    SyncStatus.Trouble -> SyncWords("Some videos could not be copied", "Backseat keeps trying while the phones are connected.", warns = true)
    is SyncStatus.Waiting -> when (status.why) {
        SyncWait.NoWifi -> SyncWords("New videos are copied over Wi-Fi", "When both phones are on the same Wi-Fi and this app is open.")
        SyncWait.OldPlayer -> SyncWords("Update Backseat on the player", "This one cannot hand out its videos.", warns = true)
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
                    if (status == SyncStatus.Waiting(SyncWait.Hotspot)) SmallKey("sync_now", "Copy now", onCopyNow)
                    SmallKey("sync_off", "Turn off") { onSync(false) }
                }
            }
        }
    }
}

/** 950 MB, 3.2 GB: in thousands, as phones count their storage; never "0 MB". */
internal fun formatBytes(bytes: Long): String {
    val mb = (bytes + 500_000) / 1_000_000
    if (mb < 1_000) return "${maxOf(1, mb)} MB"
    val tenths = (bytes + 50_000_000) / 100_000_000
    return "${tenths / 10}.${tenths % 10} GB"
}
