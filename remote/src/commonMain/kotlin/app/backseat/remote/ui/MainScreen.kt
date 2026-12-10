package app.backseat.remote.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.protocol.SEEK_STEP_MS
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.RemoteUiState

internal const val STATUS_SEARCHING = "Searching…"
internal const val STATUS_NOT_CONNECTED = "Not connected — is the hotspot on?"
internal const val STATUS_VERSION = "Update the app on both phones"

private val GAP = 8.dp
private val PAD = 8.dp
private val PROGRESS_HEIGHT = 56.dp
private const val STATUS_SP = 22f // never below 18 sp: read at a glance
private val STATUS_PADDING = 8.dp
private val MIN_TOP_AREA = 56.dp
private const val ROWS = 5 // seek, volume, brightness, navigation, Videos

/** `m:ss`, or `h:mm:ss` from one hour. */
internal fun formatTime(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val ss = (total % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$ss" else "$m:$ss"
}

private fun statusText(status: ConnectionStatus): String? = when (status) {
    ConnectionStatus.Searching -> STATUS_SEARCHING
    ConnectionStatus.NotConnected -> STATUS_NOT_CONNECTED
    ConnectionStatus.VersionMismatch -> STATUS_VERSION
    ConnectionStatus.Connected -> null
}

/**
 * The driving screen. Shows only what [ui] says; a press calls [onCommand] and nothing else changes.
 * [thumbs] supplies the current video's thumbnail for the top area (none without it).
 */
@Composable
fun MainScreen(
    ui: RemoteUiState,
    cameraFrame: ByteArray?,
    onCommand: (Command) -> Unit,
    onVideos: () -> Unit,
    thumbs: Thumbs? = null,
) {
    val connected = ui.status == ConnectionStatus.Connected
    val player = ui.player.takeIf { connected }
    val status = statusText(ui.status)
    // Only with the camera on: a frame the view model has not cleared yet never outlives what the Android reports.
    val cameraOn = player?.cameraOn == true
    val frame = cameraFrame.takeIf { cameraOn }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val landscape = maxWidth > maxHeight
        // The status box is as tall as its text needs where it really goes (one or two lines, whatever the
        // font), so the layout arithmetic below counts the true height and nothing can be clipped.
        val statusWidth = if (landscape) (maxWidth - PAD * 3) / 2 else maxWidth - PAD * 2
        val statusHeight = if (status != null) rememberStatusHeight(status, statusWidth) else 0.dp
        val statusExtra = if (status != null) statusHeight + GAP else 0.dp

        val top: @Composable (Modifier) -> Unit = { modifier ->
            TopAreaBox(
                title = player?.title,
                videoId = player?.videoId,
                thumbs = thumbs,
                cameraFrame = frame,
                enabled = player != null,
                onTap = { player?.let { onCommand(Command.SetCamera(!it.cameraOn)) } },
                modifier = modifier,
            )
        }
        val videos: @Composable (Dp) -> Unit = { rowHeight ->
            BigButton("btn_videos", Modifier.fillMaxWidth().height(rowHeight), enabled = connected, onClick = onVideos) {
                Label("Videos", it, size = 28f)
            }
        }

        if (landscape) {
            // Four control rows share the height; they shrink (88 -> 72 dp) rather than scroll. The camera
            // changes nothing here: the rows have a column of their own.
            val fit = (maxHeight - PAD * 2 - GAP * 3) / 4
            val rowHeight = fit.coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            val needsScroll = fit < BUTTON_MIN_HEIGHT
            Row(
                Modifier.fillMaxWidth()
                    .then(
                        if (needsScroll) {
                            Modifier.verticalScroll(rememberScrollState()).height(rowHeight * 4 + GAP * 3 + PAD * 2)
                        } else Modifier.fillMaxHeight(),
                    )
                    .padding(PAD),
                horizontalArrangement = Arrangement.spacedBy(PAD),
            ) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(GAP)) {
                    top(Modifier.weight(1f).heightIn(min = MIN_TOP_AREA).fillMaxWidth())
                    ProgressBar(player?.positionMs, player?.durationMs)
                    if (status != null) StatusLine(status, statusHeight)
                    videos(rowHeight)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(GAP)) {
                    Controls(player, onCommand, rowHeight)
                }
            }
        } else {
            // Five rows (four of controls, Videos) share what the progress bar and status leave, keeping
            // MIN_TOP_AREA for the top area; they shrink (88 -> 72 dp) rather than scroll.
            val fixed = PAD * 2 + PROGRESS_HEIGHT + GAP * 6 + statusExtra + MIN_TOP_AREA
            val fit = (maxHeight - fixed) / ROWS
            // With the camera on (as the Android reports it, not whether a frame is in), the rows give the
            // picture all they can: their floor. Following the frames would make them jump at every stall.
            val rowHeight = if (cameraOn) BUTTON_MIN_HEIGHT else fit.coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            val needsScroll = fit < BUTTON_MIN_HEIGHT
            val topHeight: Dp = maxHeight - (fixed - MIN_TOP_AREA) - rowHeight * ROWS
            Column(
                Modifier.fillMaxSize().then(if (needsScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(PAD),
                verticalArrangement = Arrangement.spacedBy(GAP),
            ) {
                top(Modifier.fillMaxWidth().height(topHeight.coerceAtLeast(MIN_TOP_AREA)))
                ProgressBar(player?.positionMs, player?.durationMs)
                if (status != null) StatusLine(status, statusHeight)
                Controls(player, onCommand, rowHeight)
                videos(rowHeight)
            }
        }
    }
}

/** Four rows of controls (seek, volume, brightness, navigation); emitted into the caller's column. */
@Composable
private fun Controls(player: PlayerState?, onCommand: (Command) -> Unit, rowHeight: Dp) {
    val enabled = player != null
    val loaded = player?.videoId != null
    val gap = Arrangement.spacedBy(GAP)

    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = gap) {
        BigButton("btn_back10", Modifier.weight(1f).fillMaxHeight(), "Back 10 seconds", enabled && loaded,
            onClick = { onCommand(Command.SeekBy(-SEEK_STEP_MS)) }) { Label("−10", it, 28f) }
        // With nothing loaded too: the Android then resumes the last video (spec 6.5).
        BigButton("btn_playpause", Modifier.weight(1.4f).fillMaxHeight(), if (player?.playing == true) "Pause" else "Play",
            enabled, onClick = { onCommand(Command.TogglePlay) }) {
            GlyphIcon(if (player?.playing == true) Glyph.Pause else Glyph.Play, it)
        }
        BigButton("btn_fwd10", Modifier.weight(1f).fillMaxHeight(), "Forward 10 seconds", enabled && loaded,
            onClick = { onCommand(Command.SeekBy(SEEK_STEP_MS)) }) { Label("+10", it, 28f) }
    }
    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = gap) {
        StepRow("vol", "Vol", enabled, player?.let { "${it.volume} / ${it.volumeMax}" },
            down = { onCommand(Command.VolumeStep(-1)) }, up = { onCommand(Command.VolumeStep(1)) })
    }
    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = gap) {
        StepRow("bright", "Light", enabled, player?.let { "${it.brightness} / $BRIGHTNESS_MAX" },
            down = { onCommand(Command.BrightnessStep(-1)) }, up = { onCommand(Command.BrightnessStep(1)) })
    }
    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = gap) {
        BigButton("btn_prev", Modifier.weight(1f).fillMaxHeight(), "Previous video", enabled && loaded,
            onClick = { onCommand(Command.Previous) }) { GlyphIcon(Glyph.Previous, it) }
        BigButton("btn_next", Modifier.weight(1f).fillMaxHeight(), "Next video", enabled && loaded,
            onClick = { onCommand(Command.Next) }) { GlyphIcon(Glyph.Next, it) }
        val locked = player?.locked == true
        // Off while sleeping: Sleep holds the lock and restores the one from before, so a press could
        // only change what is restored, with nothing to show for it.
        BigButton("btn_lock", Modifier.weight(1f).fillMaxHeight(), if (locked) "Lock on" else "Lock off", enabled && !player.sleeping, filled = locked,
            onClick = { player?.let { onCommand(Command.SetLock(!it.locked)) } }) { Label("Lock", it) }
        val sleeping = player?.sleeping == true
        BigButton("btn_sleep", Modifier.weight(1f).fillMaxHeight(), if (sleeping) "Sleep on" else "Sleep off", enabled, filled = sleeping,
            onClick = { player?.let { onCommand(Command.SetSleep(!it.sleeping)) } }) { Label("Sleep", it) }
    }
}

/** `[ − ]  7 / 15  [ + ]` with the level between the pair; a dash when there is no level. */
@Composable
private fun RowScope.StepRow(
    key: String,
    name: String,
    enabled: Boolean,
    level: String?,
    down: () -> Unit,
    up: () -> Unit,
) {
    BigButton("btn_${key}_down", Modifier.weight(1f).fillMaxHeight(), "$name down", enabled, onClick = down) { Label("−", it, 40f) }
    Box(Modifier.weight(1.3f).fillMaxHeight(), contentAlignment = Alignment.Center) {
        Column(Modifier.testTag("level_$key").semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Label(name, Color.White, 20f, bold = false)
            Label(level ?: "–", Color.White, 32f)
        }
    }
    BigButton("btn_${key}_up", Modifier.weight(1f).fillMaxHeight(), "$name up", enabled, onClick = up) { Label("+", it, 40f) }
}

@Composable
private fun TopAreaBox(
    title: String?,
    videoId: String?,
    thumbs: Thumbs?,
    cameraFrame: ByteArray?,
    enabled: Boolean,
    onTap: () -> Unit,
    modifier: Modifier,
) {
    // Keyed by the video: a new video starts without a picture, never with the previous one's.
    val thumb = if (thumbs != null && videoId != null) key(videoId) { rememberThumb(thumbs, videoId) } else null
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF1C1C1C))
            .testTag("top_area")
            .clickable(enabled = enabled, role = Role.Button, onClick = onTap), // over any picture too
        contentAlignment = Alignment.Center,
    ) {
        val video = @Composable { VideoCard(title, thumb) }
        // Until the first frame has decoded, the video's thumbnail and title stay.
        if (cameraFrame != null) CameraView(cameraFrame, Modifier.fillMaxSize(), placeholder = video) else video()
    }
}

/** The thumbnail fitted and centred, the title on a dark band along its bottom; without one, the title centred. */
@Composable
private fun VideoCard(title: String?, thumb: ImageBitmap?) {
    if (thumb == null) {
        Label(title ?: "Nothing playing", Color.White, 28f, modifier = Modifier.padding(16.dp))
        return
    }
    Box(Modifier.fillMaxSize()) {
        Image(thumb, contentDescription = null, Modifier.fillMaxSize().testTag("top_thumb"), contentScale = ContentScale.Fit)
        if (title != null) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xB3000000))
                    .padding(horizontal = 12.dp, vertical = 6.dp).testTag("top_title_band"),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    title,
                    style = TextStyle(color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ProgressBar(positionMs: Long?, durationMs: Long?) {
    val fraction: Float
    val text: String
    if (positionMs != null && durationMs != null && durationMs > 0) {
        fraction = (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        text = "${formatTime(positionMs)} / ${formatTime(durationMs)}"
    } else {
        fraction = 0f
        text = "–"
    }
    Row(
        Modifier.fillMaxWidth().height(PROGRESS_HEIGHT).testTag("progress").semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.weight(1f).height(16.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF444444))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(Color.White))
        }
        Label(text, Color.White, 22f)
    }
}

private val statusStyle
    get() = TextStyle(fontSize = STATUS_SP.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)

/** Height of [text] laid out in [width] at the status size, plus padding, in this platform's font. */
@Composable
private fun rememberStatusHeight(text: String, width: Dp): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(text, width, density, measurer) {
        val px = with(density) { width.roundToPx() }
        val laidOut = measurer.measure(text, statusStyle, constraints = Constraints(maxWidth = px))
        with(density) { laidOut.size.height.toDp() } + STATUS_PADDING
    }
}

@Composable
private fun StatusLine(text: String, height: Dp) {
    Box(Modifier.fillMaxWidth().height(height).testTag("status_box"), contentAlignment = Alignment.Center) {
        Label(text, Color(0xFFFFD54F), STATUS_SP, modifier = Modifier.fillMaxWidth().testTag("status_line"))
    }
}
