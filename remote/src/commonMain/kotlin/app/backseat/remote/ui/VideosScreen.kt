package app.backseat.remote.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.backseat.protocol.Command
import app.backseat.protocol.VideoItem
import app.backseat.remote.RemoteUiState

private val ROW_MIN_HEIGHT = 72.dp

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
) {
    val player = ui.player
    val sections = ui.library?.sections.orEmpty().filter { it.videos.isNotEmpty() }
    Column(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BigButton("btn_back", Modifier.fillMaxWidth().height(BUTTON_HEIGHT), "Back", onClick = onBackButton) { Label("Back", it, 28f) }
        if (player?.videoId != null) {
            SeekBar(player.positionMs, player.durationMs) { onCommand(Command.SeekTo(it)) }
        }
        if (ui.library == null) {
            // Not fetched yet (or the fetch is being retried): never an empty list that looks like no videos.
            Box(Modifier.fillMaxSize().testTag("library_loading").semantics(mergeDescendants = true) {}, contentAlignment = Alignment.Center) {
                Label("Getting the videos from the child's phone…", Color.White, 24f, modifier = Modifier.padding(24.dp))
            }
        } else if (sections.isEmpty()) {
            Box(Modifier.fillMaxSize().testTag("empty_library").semantics(mergeDescendants = true) {}, contentAlignment = Alignment.Center) {
                Label("No videos on the child's phone yet.", Color.White, 24f, modifier = Modifier.padding(24.dp))
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sections.forEachIndexed { sectionIndex, section ->
                    item(key = "header_$sectionIndex") {
                        Label(section.name, Color(0xFFFFD54F), 22f, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    // Keys come from positions as well as ids, so duplicates sent by the Android cannot crash.
                    itemsIndexed(section.videos, key = { index, video -> "row_${sectionIndex}_${index}_${video.id}" }) { _, video ->
                        VideoRow(video, thumbs) {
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
private fun rememberOwnThumbs(thumb: suspend (String) -> ByteArray?): Thumbs {
    val thumbs = remember(thumb) { Thumbs(thumb) }
    DisposableEffect(thumbs) { onDispose { thumbs.close() } }
    return thumbs
}

@Composable
private fun VideoRow(video: VideoItem, thumbs: Thumbs, onClick: () -> Unit) {
    val image = if (video.playable) rememberThumb(thumbs, video.id) else null
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_MIN_HEIGHT)
            .alpha(if (video.playable) 1f else 0.35f)
            .clip(RoundedCornerShape(12.dp))
            .background(ButtonFill)
            .testTag("video_row_${video.id}")
            .clickable(enabled = video.playable, role = Role.Button, onClick = onClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(width = 96.dp, height = 56.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF444444)),
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) {
                Image(
                    image, contentDescription = null,
                    Modifier.fillMaxSize().testTag("thumb_image_${video.id}"),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(Modifier.fillMaxSize().testTag("thumb_placeholder_${video.id}"))
            }
        }
        Column(Modifier.weight(1f)) {
            BasicTitle(video.title)
            if (video.positionMs > 0) Label("partly watched", Color(0xFFFFD54F), 16f, bold = false)
        }
    }
}

@Composable
private fun BasicTitle(title: String) {
    BasicText(
        title,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = Color.White, fontSize = 20.sp),
    )
}

/**
 * Draggable position bar. While a finger is down it shows the dragged position; on release it
 * calls [onSeek] once. It never calls it while dragging, and never changes by itself: after the
 * release it shows whatever the Android reports.
 */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Long) -> Unit) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val currentDuration by rememberUpdatedState(durationMs)
    val currentOnSeek by rememberUpdatedState(onSeek)
    val fraction = dragged
        ?: if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val shownMs = if (dragged != null) (fraction * durationMs).toLong() else positionMs
    Row(Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag("seek_bar")
                .semantics { contentDescription = "Seek bar" }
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
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.fillMaxWidth().height(24.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF444444))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Color.White))
            }
        }
        Label("${formatTime(shownMs)} / ${formatTime(durationMs)}", Color.White, 20f, modifier = Modifier.width(150.dp))
    }
}
