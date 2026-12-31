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
import app.backseat.remote.resources.Res
import app.backseat.remote.resources.add_failed
import app.backseat.remote.resources.add_from_files
import app.backseat.remote.resources.add_from_photos
import app.backseat.remote.resources.adding
import app.backseat.remote.resources.ask_here
import app.backseat.remote.resources.ask_line
import app.backseat.remote.resources.ask_new
import app.backseat.remote.resources.ask_there
import app.backseat.remote.resources.cant_play_here
import app.backseat.remote.resources.copy
import app.backseat.remote.resources.copy_all
import app.backseat.remote.resources.copy_none
import app.backseat.remote.resources.copy_now
import app.backseat.remote.resources.copy_videos
import app.backseat.remote.resources.copying_detail
import app.backseat.remote.resources.copying_here
import app.backseat.remote.resources.copying_there
import app.backseat.remote.resources.full_detail
import app.backseat.remote.resources.keep
import app.backseat.remote.resources.looking
import app.backseat.remote.resources.no_videos_here
import app.backseat.remote.resources.not_now
import app.backseat.remote.resources.old_player
import app.backseat.remote.resources.old_player_detail
import app.backseat.remote.resources.on_the_player
import app.backseat.remote.resources.on_this_phone
import app.backseat.remote.resources.only_on_the_player
import app.backseat.remote.resources.only_on_the_player_hint
import app.backseat.remote.resources.phone_full
import app.backseat.remote.resources.player_full
import app.backseat.remote.resources.remove
import app.backseat.remote.resources.remove_detail
import app.backseat.remote.resources.remove_from_phone
import app.backseat.remote.resources.remove_question
import app.backseat.remote.resources.same
import app.backseat.remote.resources.same_but
import app.backseat.remote.resources.same_but_detail
import app.backseat.remote.resources.size_gb
import app.backseat.remote.resources.size_mb
import app.backseat.remote.resources.stays_on_player
import app.backseat.remote.resources.sync_off
import app.backseat.remote.resources.sync_off_detail
import app.backseat.remote.resources.to_be_copied
import app.backseat.remote.resources.trouble
import app.backseat.remote.resources.trouble_detail
import app.backseat.remote.resources.turn_off
import app.backseat.remote.resources.wait_wifi
import app.backseat.remote.resources.wait_wifi_detail
import app.backseat.remote.resources.waits
import app.backseat.remote.resources.waits_busy
import app.backseat.remote.resources.waits_hotspot
import app.backseat.remote.resources.waits_hotspot_detail
import app.backseat.remote.resources.waits_phone_battery
import app.backseat.remote.resources.waits_player_battery
import app.backseat.remote.videos.PhoneVideo
import app.backseat.remote.videos.PhoneVideos
import app.backseat.remote.videos.PlayerVideo
import app.backseat.remote.videos.SyncStatus
import app.backseat.remote.videos.SyncWait
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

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
        for ((tag, name, here) in listOf(Triple("place_player", stringResource(Res.string.on_the_player), false), Triple("place_phone", stringResource(Res.string.on_this_phone), true))) {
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
                    Label(stringResource(Res.string.no_videos_here), c.muted, 20f, FontWeight.SemiBold, modifier = Modifier.fillMaxWidth().padding(24.dp).testTag("phone_empty"))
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
                        BasicText(stringResource(Res.string.only_on_the_player), style = textStyle(20f, FontWeight.Bold))
                        BasicText(stringResource(Res.string.only_on_the_player_hint), style = textStyle(15f, FontWeight.Medium, c.muted))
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
            SmallKey("add_photos", stringResource(Res.string.add_from_photos), enabled = !adding, kind = KeyKind.Plain, onClick = adder::fromPhotos)
            SmallKey("add_files", stringResource(Res.string.add_from_files), enabled = !adding, kind = KeyKind.Plain, onClick = adder::fromFiles)
        }
        val (text, warns) = when (val s = status) {
            AddStatus.Idle -> null to false
            is AddStatus.Adding -> pluralStringResource(Res.plurals.adding, s.left, s.left) to false
            is AddStatus.Failed -> pluralStringResource(Res.plurals.add_failed, s.count, s.count) to true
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
                    val sub = if (video.playable) formatTime(video.durationMs) else stringResource(Res.string.cant_play_here)
                    BasicText(sub, style = textStyle(15f, FontWeight.Medium, if (video.playable) c.muted else ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        BigButton("remove_${video.name}", Modifier.size(width = SMALL_KEY, height = SMALL_KEY + KEY_EDGE), stringResource(Res.string.remove_from_phone, video.title), radius = 16.dp, onClick = onRemove) {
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
            Label(stringResource(if (someWanted) Res.string.copy_none else Res.string.copy_all), it, 16f, FontWeight.SemiBold, minSize = 13f)
        }
    }
}

@Composable
private fun PlayerOnlyRow(video: PlayerVideo, thumbs: Thumbs, onToggle: () -> Unit) {
    val c = colors
    val image = rememberThumb(thumbs, video.id)
    val fate = stringResource(if (video.skipped) Res.string.stays_on_player else Res.string.to_be_copied, formatBytes(video.bytes))
    BigButton(
        "player_video_${video.name}", Modifier.fillMaxWidth().heightIn(min = ROW_MIN_HEIGHT).semantics { selected = !video.skipped },
        radius = 20.dp, edgeHeight = 3.dp, onClick = onToggle,
    ) { ink ->
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Thumb(image, 100.dp, 56.dp, video.id, playable = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(video.title, style = textStyle(18f, FontWeight.SemiBold, if (video.skipped) c.muted else ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                BasicText(fate, style = textStyle(15f, FontWeight.Medium, c.muted), maxLines = 2)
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
        BasicText(stringResource(Res.string.remove_question, video.title), style = textStyle(18f, FontWeight.SemiBold))
        BasicText(stringResource(Res.string.remove_detail), style = textStyle(15f, FontWeight.Medium, c.muted))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallKey("remove_yes", stringResource(Res.string.remove), onClick = onRemove)
            SmallKey("remove_no", stringResource(Res.string.keep), onClick = onKeep)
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

@Composable
internal fun syncWords(status: SyncStatus): SyncWords = when (status) {
    SyncStatus.Off -> SyncWords(stringResource(Res.string.sync_off), stringResource(Res.string.sync_off_detail))
    is SyncStatus.Ask -> {
        val here = if (status.count > 0) pluralStringResource(Res.plurals.ask_here, status.count, status.count, formatBytes(status.bytes)) else null
        val there = if (status.toPlayer > 0) pluralStringResource(Res.plurals.ask_there, status.toPlayer, status.toPlayer, formatBytes(status.bytesToPlayer)) else null
        SyncWords(stringResource(Res.string.ask_line), listOfNotNull(here, there, stringResource(Res.string.ask_new)).joinToString(" "))
    }
    SyncStatus.Looking -> SyncWords(stringResource(Res.string.looking))
    is SyncStatus.Copying -> SyncWords(
        stringResource(if (status.toPlayer) Res.string.copying_there else Res.string.copying_here, status.number, status.of),
        stringResource(Res.string.copying_detail, formatBytes(status.copied), formatBytes(status.bytes)),
    )
    is SyncStatus.Same ->
        if (status.skipped == 0) SyncWords(stringResource(Res.string.same))
        else SyncWords(
            pluralStringResource(Res.plurals.same_but, status.skipped, status.skipped),
            pluralStringResource(Res.plurals.same_but_detail, status.skipped),
        )
    is SyncStatus.NoRoom -> SyncWords(
        stringResource(if (status.onPlayer) Res.string.player_full else Res.string.phone_full), stringResource(Res.string.full_detail, formatBytes(status.missing)), warns = true,
    )
    SyncStatus.Trouble -> SyncWords(stringResource(Res.string.trouble), stringResource(Res.string.trouble_detail), warns = true)
    is SyncStatus.Waiting -> when (status.why) {
        SyncWait.NoWifi -> SyncWords(stringResource(Res.string.wait_wifi), stringResource(Res.string.wait_wifi_detail))
        SyncWait.OldPlayer -> SyncWords(stringResource(Res.string.old_player), stringResource(Res.string.old_player_detail), warns = true)
        SyncWait.Busy -> SyncWords(stringResource(Res.string.waits), stringResource(Res.string.waits_busy))
        SyncWait.Hotspot -> SyncWords(stringResource(Res.string.waits_hotspot), stringResource(Res.string.waits_hotspot_detail))
        SyncWait.PlayerBattery -> SyncWords(stringResource(Res.string.waits), stringResource(Res.string.waits_player_battery))
        SyncWait.PhoneBattery -> SyncWords(stringResource(Res.string.waits), stringResource(Res.string.waits_phone_battery))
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
                status == SyncStatus.Off -> SmallKey("sync_on", stringResource(Res.string.copy_videos)) { onSync(true) }
                status is SyncStatus.Ask -> {
                    SmallKey("sync_on", stringResource(Res.string.copy)) { onSync(true) }
                    SmallKey("sync_off", stringResource(Res.string.not_now)) { onSync(false) }
                }
                else -> {
                    if (status == SyncStatus.Waiting(SyncWait.Hotspot)) SmallKey("sync_now", stringResource(Res.string.copy_now), onClick = onCopyNow)
                    SmallKey("sync_off", stringResource(Res.string.turn_off)) { onSync(false) }
                }
            }
        }
    }
}

/** 950 MB, 3.2 GB: in thousands, as phones count their storage, with the language's decimal mark; never "0 MB". */
@Composable
internal fun formatBytes(bytes: Long): String {
    val mb = (bytes + 500_000) / 1_000_000
    if (mb < 1_000) return stringResource(Res.string.size_mb, maxOf(1, mb).toInt())
    val tenths = (bytes + 50_000_000) / 100_000_000
    return stringResource(Res.string.size_gb, (tenths / 10).toInt(), (tenths % 10).toInt())
}
