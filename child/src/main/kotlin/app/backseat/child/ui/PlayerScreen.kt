package app.backseat.child.ui

import android.graphics.Color as AndroidColor
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.backseat.child.R
import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.protocol.SEEK_STEP_MS
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The video, full screen, with an overlay of controls that hides [OVERLAY_HIDE_MS] after the last
 * touch; a tap shows it again. Everything shown comes from [state]; every control goes to [send].
 * While locked the controls are hidden (and stay hidden after unlocking until a tap).
 */
@Composable
fun PlayerScreen(state: PlayerState, player: ExoPlayer, send: (Command) -> Unit, backEnabled: Boolean) {
    var overlayShown by remember { mutableStateOf(true) }
    var touches by remember { mutableIntStateOf(0) }
    var touching by remember { mutableStateOf(false) }

    LaunchedEffect(overlayShown, touches, touching) {
        if (overlayShown && !touching) {
            delay(OVERLAY_HIDE_MS)
            overlayShown = false
        }
    }
    LaunchedEffect(state.locked) {
        if (state.locked) overlayShown = false
    }
    // [backEnabled] is false while a parent screen or PIN pad covers the player: Back is theirs then.
    BackHandler(enabled = backEnabled && !state.locked) { send(Command.Stop) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Sees every touch before the controls do, without taking it from them.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        touching = event.changes.any { it.pressed }
                        touches++
                    }
                }
            },
    ) {
        VideoSurface(player)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { overlayShown = true } },
        )
        AnimatedVisibility(visible = overlayShown && !state.locked, enter = fadeIn(), exit = fadeOut()) {
            Overlay(state, send)
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(player: ExoPlayer) {
    AndroidView(
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                setShutterBackgroundColor(AndroidColor.BLACK)
                this.player = player
            }
        },
        onRelease = { it.player = null },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun Overlay(state: PlayerState, send: (Command) -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .windowInsetsPadding(WindowInsets.displayCutout)
            // The dimmed background covers the whole screen; the controls keep clear of the sides.
            .padding(horizontal = LocalSideInset.current, vertical = 16.dp),
    ) {
        Row(Modifier.align(Alignment.TopStart), verticalAlignment = Alignment.CenterVertically) {
            ControlButton(R.drawable.ic_arrow_back, R.string.back_to_library, 64.dp) { send(Command.Stop) }
            Text(
                state.title.orEmpty(),
                color = Color.White,
                fontSize = 22.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        Row(
            Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ControlButton(R.drawable.ic_skip_previous, R.string.previous, 72.dp) { send(Command.Previous) }
            SkipButton(forward = false) { send(Command.SeekBy(-SEEK_STEP_MS)) }
            if (state.playing) {
                ControlButton(R.drawable.ic_pause, R.string.pause, 104.dp) { send(Command.TogglePlay) }
            } else {
                ControlButton(R.drawable.ic_play, R.string.play, 104.dp) { send(Command.TogglePlay) }
            }
            SkipButton(forward = true) { send(Command.SeekBy(SEEK_STEP_MS)) }
            ControlButton(R.drawable.ic_skip_next, R.string.next, 72.dp) { send(Command.Next) }
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            SeekBar(state, send)
            Row(verticalAlignment = Alignment.CenterVertically) {
                LevelSlider(
                    icon = R.drawable.ic_volume,
                    label = R.string.volume,
                    level = state.volume,
                    max = state.volumeMax,
                    onStep = { send(Command.VolumeStep(it)) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(48.dp))
                LevelSlider(
                    icon = R.drawable.ic_brightness,
                    label = R.string.brightness,
                    level = state.brightness,
                    max = BRIGHTNESS_MAX,
                    onStep = { send(Command.BrightnessStep(it)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Shows where a drag would seek to, and seeks only when the drag ends. */
@Composable
private fun SeekBar(state: PlayerState, send: (Command) -> Unit) {
    var dragged by remember { mutableStateOf<Long?>(null) }
    val duration = state.durationMs.coerceAtLeast(0)
    val shown = (dragged ?: state.positionMs).coerceIn(0, duration)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TimeText(formatTime(shown))
        Slider(
            value = shown.toFloat(),
            onValueChange = { dragged = it.toLong() },
            onValueChangeFinished = {
                dragged?.let { send(Command.SeekTo(it)) }
                dragged = null
            },
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            enabled = duration > 0,
            colors = sliderColors(),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        TimeText(formatTime(duration))
    }
}

/**
 * A slider for a level 0…[max]. While dragging it shows the level asked for and sends one step for
 * each change; afterwards it shows [level] from the state again.
 */
@Composable
private fun LevelSlider(icon: Int, label: Int, level: Int, max: Int, onStep: (Int) -> Unit, modifier: Modifier) {
    var drag by remember { mutableStateOf<LevelDrag?>(null) }
    var dragged by remember { mutableStateOf<Int?>(null) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), stringResource(label), tint = Color.White, modifier = Modifier.size(32.dp))
        Slider(
            value = (dragged ?: level).coerceIn(0, max.coerceAtLeast(0)).toFloat(),
            onValueChange = { value ->
                val current = drag ?: LevelDrag(level).also { drag = it }
                val target = value.roundToInt()
                dragged = target
                val step = current.stepTo(target)
                if (step != 0) onStep(step)
            },
            onValueChangeFinished = {
                drag = null
                dragged = null
            },
            valueRange = 0f..max.coerceAtLeast(1).toFloat(),
            steps = (max - 1).coerceAtLeast(0),
            enabled = max > 0,
            colors = sliderColors(),
            modifier = Modifier.weight(1f).padding(start = 12.dp),
        )
    }
}

@Composable
private fun ControlButton(icon: Int, label: Int, size: Dp, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(size)) {
        Icon(painterResource(icon), stringResource(label), tint = Color.White, modifier = Modifier.size(size * 0.7f))
    }
}

/** A circular arrow with "10" in it, turning back or (mirrored) forward. */
@Composable
private fun SkipButton(forward: Boolean, onClick: () -> Unit) {
    val label = if (forward) R.string.forward_10 else R.string.back_10
    IconButton(onClick = onClick, modifier = Modifier.size(72.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_replay),
                stringResource(label),
                tint = Color.White,
                modifier = Modifier.size(56.dp).graphicsLayer { if (forward) scaleX = -1f },
            )
            Text("10", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun TimeText(text: String) {
    Text(text, color = Color.White, fontSize = 18.sp)
}

@Composable
private fun sliderColors() = SliderDefaults.colors(
    thumbColor = Color.White,
    activeTrackColor = Color.White,
    inactiveTrackColor = Color.White.copy(alpha = 0.3f),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

private const val OVERLAY_HIDE_MS = 4_000L
