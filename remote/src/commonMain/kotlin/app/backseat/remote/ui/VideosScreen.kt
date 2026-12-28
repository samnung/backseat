package app.backseat.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.protocol.VideoItem
import app.backseat.remote.RemoteUiState
import app.backseat.remote.resources.Res
import app.backseat.remote.resources.back
import app.backseat.remote.resources.cant_play
import app.backseat.remote.resources.drag_to_seek
import app.backseat.remote.resources.getting_videos
import app.backseat.remote.resources.nas_title
import app.backseat.remote.resources.no_videos_player
import app.backseat.remote.resources.nothing_playing
import app.backseat.remote.resources.partly_watched
import app.backseat.remote.resources.playing_mark
import app.backseat.remote.resources.seek_bar
import app.backseat.remote.resources.videos
import org.jetbrains.compose.resources.stringResource

private val ROW_MIN_HEIGHT = 76.dp
private val PAD = 16.dp

/**
 * [onBack] is called after a row was tapped (the press that matters already sent `PlayVideo`);
 * [onBackButton] when the Back button is pressed. The two differ only when the caller wants one
 * haptic tick per press.
 *
 * The library for when the car is stopped. [thumbs] is normally kept by the caller so decoded
 * thumbnails survive leaving and re-entering the screen; by default it lives as long as this screen.
 */
@Composable
fun VideosScreen(
    ui: RemoteUiState,
    thumb: suspend (String) -> ByteArray?,
    onCommand: (Command) -> Unit,
    onBack: () -> Unit,
    onBackButton: () -> Unit = onBack,
    thumbs: Thumbs = rememberOwnThumbs(thumb),
    /** The switch to the videos of this phone, where it can have any. */
    places: (@Composable () -> Unit)? = null,
    /** Opens the shows on the NAS, where the player can fetch them. */
    onNas: (() -> Unit)? = null,
) {
    val c = colors
    val player = ui.player
    val sections = ui.library?.sections.orEmpty().filter { it.videos.isNotEmpty() }
    Column(
        Modifier.fillMaxSize().background(c.ground).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = PAD, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        VideosHeader(onBackButton, onNas?.let { { NasKey(it) } })
        places?.invoke()
        if (player?.videoId != null) {
            NowPlaying(player, thumbs) { onCommand(Command.SeekTo(it)) }
        }
        if (ui.library == null) {
            // Not fetched yet (or the fetch is being retried): never an empty list that looks like no videos.
            Box(Modifier.fillMaxSize().testTag("library_loading").semantics(mergeDescendants = true) {}, contentAlignment = Alignment.Center) {
                Label(stringResource(Res.string.getting_videos), c.muted, 20f, FontWeight.SemiBold, modifier = Modifier.padding(24.dp))
            }
        } else if (sections.isEmpty()) {
            Box(Modifier.fillMaxSize().testTag("empty_library").semantics(mergeDescendants = true) {}, contentAlignment = Alignment.Center) {
                Label(stringResource(Res.string.no_videos_player), c.muted, 20f, FontWeight.SemiBold, modifier = Modifier.padding(24.dp))
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
                sections.forEachIndexed { sectionIndex, section ->
                    item(key = "header_$sectionIndex") {
                        BasicText(
                            section.name, Modifier.fillMaxWidth().padding(top = if (sectionIndex == 0) 0.dp else 8.dp),
                            style = textStyle(17f, FontWeight.SemiBold, c.muted),
                        )
                    }
                    // Keys come from positions as well as ids, so duplicates sent by the Android cannot crash.
                    itemsIndexed(section.videos, key = { index, video -> "row_${sectionIndex}_${index}_${video.id}" }) { _, video ->
                        VideoRow(video, thumbs, current = video.id == player?.videoId) {
                            onCommand(Command.PlayVideo(video.id))
                            onBack()
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun VideosHeader(onBack: () -> Unit, end: (@Composable () -> Unit)? = null) = ScreenHeader(stringResource(Res.string.videos), onBack, end)

/** The back key, the screen's [title], and at the right a key of the screen's own. */
@Composable
internal fun ScreenHeader(title: String, onBack: () -> Unit, end: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        BigButton("btn_back", Modifier.size(width = BUTTON_HEIGHT, height = BUTTON_MIN_HEIGHT), stringResource(Res.string.back), radius = 20.dp, onClick = onBack) {
            GlyphIcon(Glyph.Back, it, 30.dp)
        }
        Label(title, colors.ink, 26f, FontWeight.Bold, Modifier.weight(1f, fill = false), minSize = 13f)
        if (end != null) {
            Spacer(Modifier.weight(0.01f))
            end()
        }
    }
}

/** Opens the shows on the NAS; at the right of the header. */
@Composable
internal fun NasKey(onClick: () -> Unit) {
    BigButton("btn_nas", Modifier.size(width = 132.dp, height = BUTTON_MIN_HEIGHT), radius = 20.dp, onClick = onClick) {
        Label(stringResource(Res.string.nas_title), it, 17f, FontWeight.SemiBold, Modifier.padding(horizontal = 10.dp), minSize = 12f)
    }
}

@Composable
private fun rememberOwnThumbs(thumb: suspend (String) -> ByteArray?): Thumbs {
    val thumbs = remember(thumb) { Thumbs(thumb) }
    DisposableEffect(thumbs) { onDispose { thumbs.close() } }
    return thumbs
}

@Composable
internal fun Thumb(image: ImageBitmap?, width: Dp, height: Dp, id: String, playable: Boolean) {
    // The placeholder in a colour that shows on the row's own (enabled or dimmed) in both themes.
    val ground = if (playable) colors.media else colors.track
    Box(Modifier.size(width = width, height = height).clip(RoundedCornerShape(10.dp)).background(ground)) {
        if (image != null) {
            Image(image, contentDescription = null, Modifier.fillMaxSize().testTag("thumb_image_$id"), contentScale = ContentScale.Crop)
        } else {
            Box(Modifier.fillMaxSize().testTag("thumb_placeholder_$id"))
        }
    }
}

/** A row of the library: thumbnail, title, length, and a mark (playing now, or partly watched). */
@Composable
private fun VideoRow(video: VideoItem, thumbs: Thumbs, current: Boolean, onClick: () -> Unit) {
    val c = colors
    val image = if (video.playable) rememberThumb(thumbs, video.id) else null
    BigButton(
        "video_row_${video.id}", Modifier.fillMaxWidth().heightIn(min = ROW_MIN_HEIGHT),
        enabled = video.playable, radius = 20.dp, edgeHeight = 3.dp, onClick = onClick,
    ) { ink ->
        Row(
            Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Thumb(image, 100.dp, 56.dp, video.id, video.playable)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(video.title, style = textStyle(18f, FontWeight.SemiBold, ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = if (video.playable) formatTime(video.durationMs) else stringResource(Res.string.cant_play)
                BasicText(sub, style = textStyle(15f, FontWeight.Medium, if (video.playable) c.muted else ink), maxLines = 2)
            }
            when {
                !video.playable -> Unit
                current -> PlayingMark(Modifier.testTag("mark_playing_${video.id}"))
                video.positionMs > 0 -> PartlyWatchedMark(video.positionMs, video.durationMs, Modifier.testTag("mark_partly_${video.id}"))
            }
        }
    }
}

/** Amber, as play/pause: the one the player has now. */
@Composable
private fun PlayingMark(modifier: Modifier) {
    Box(
        modifier.height(30.dp).clip(RoundedCornerShape(15.dp)).background(Amber).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(stringResource(Res.string.playing_mark), style = textStyle(15f, FontWeight.SemiBold, OnAmber), maxLines = 1)
    }
}

/** A small bar, as far as the child got; read out as "partly watched". */
@Composable
private fun PartlyWatchedMark(positionMs: Long, durationMs: Long, modifier: Modifier) {
    val c = colors
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0.08f, 1f) else 0.5f
    val spoken = stringResource(Res.string.partly_watched)
    Canvas(modifier.size(width = 56.dp, height = 8.dp).semantics { text = AnnotatedString(spoken) }) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(c.segOff, cornerRadius = r) // the meter's colours: the track would vanish on a dark row
        drawRoundRect(c.segOn, size = Size(size.width * fraction, size.height), cornerRadius = r)
    }
}

/** The current video: thumbnail and title, the seek bar, elapsed and total time. */
@Composable
private fun NowPlaying(player: PlayerState, thumbs: Thumbs, onSeek: (Long) -> Unit) {
    val c = colors
    val id = player.videoId ?: return
    val image = key(id) { rememberThumb(thumbs, id) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.card).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(width = 96.dp, height = 54.dp).clip(RoundedCornerShape(10.dp)).background(c.track)) {
                if (image != null) Image(image, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(player.title ?: stringResource(Res.string.nothing_playing), style = textStyle(18f, FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                BasicText(stringResource(Res.string.drag_to_seek), style = textStyle(15f, FontWeight.Medium, c.muted), maxLines = 2)
            }
        }
        SeekBar(player.positionMs, player.durationMs, onSeek)
    }
}

/**
 * Draggable position bar. While a finger is down it shows the dragged position; on release it
 * calls [onSeek] once. It never calls it while dragging, and never changes by itself: after the
 * release it shows whatever the Android reports.
 */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit) {
    val c = colors
    var dragged by remember { mutableStateOf<Float?>(null) }
    val seekBar = stringResource(Res.string.seek_bar)
    val currentDuration by rememberUpdatedState(durationMs)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val fraction = dragged
        ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shownMs = if (dragged != null) (fraction * durationMs).toLong() else positionMs
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(48.dp) // the bar is drawn thinner; the finger gets all of this
                .testTag("seek_bar")
                .semantics { contentDescription = seekBar }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fun at(x: Float) = (x / size.width).coerceIn(0f, 1f)
                        var last = at(down.position.x)
                        dragged = last
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull() ?: break
                                last = at(change.position.x)
                                dragged = last
                                change.consume()
                                if (!change.pressed) break
                            }
                        } finally {
                            dragged = null // also when the gesture is cancelled, so the bar cannot stay stuck
                        }
                        if (currentDuration > 0) currentOnSeek((last * currentDuration).toLong())
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val track = 12.dp.toPx()
                val knob = 16.dp.toPx()
                val ring = 4.dp.toPx()
                val top = (size.height - track) / 2
                val r = CornerRadius(track / 2)
                drawRoundRect(c.track, Offset(0f, top), Size(size.width, track), r)
                drawRoundRect(c.ink, Offset(0f, top), Size(size.width * fraction, track), r)
                val x = (size.width * fraction).coerceIn(knob, size.width - knob)
                drawCircle(c.card, knob + ring, Offset(x, size.height / 2))
                drawCircle(c.ink, knob, Offset(x, size.height / 2))
            }
        }
        // One node for "elapsed / total", read out as such; drawn at the two ends of the bar.
        val elapsed = formatTime(shownMs)
        val total = formatTime(durationMs)
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { text = AnnotatedString("$elapsed / $total") }) {
            val style = textStyle(15f, FontWeight.Medium, c.muted)
            BasicText(elapsed, Modifier.weight(1f), style = style)
            BasicText(total, style = style)
        }
    }
}

