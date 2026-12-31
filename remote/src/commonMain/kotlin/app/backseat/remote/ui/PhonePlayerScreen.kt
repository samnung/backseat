package app.backseat.remote.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.backseat.remote.resources.Res
import app.backseat.remote.resources.hold_to_close
import app.backseat.remote.resources.next_video
import app.backseat.remote.resources.pause
import app.backseat.remote.resources.play
import app.backseat.remote.resources.previous_video
import app.backseat.remote.videos.PhoneVideo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Plays a video of this phone; what it shows and how it is controlled is [PhonePlayerScreen]'s. Main thread only. */
interface VideoPlayer {
    val playing: StateFlow<Boolean>

    /** Of the open video; 0 with none. */
    val positionMs: Long

    /** Opens the video at [path] in place of the one before and plays it from [fromMs]; [onEnd] once it has played to its end. */
    fun open(path: String, fromMs: Long, onEnd: () -> Unit)
    fun play()
    fun pause()
    fun close()

    /** The moving picture, whole and in the middle of [modifier]'s space. It takes no touches. */
    @Composable
    fun Picture(modifier: Modifier)
}

/**
 * A video of this phone, full screen, in the hands of a child: it may pause, and jump to the video before or
 * after within the folder. Only [CLOSE_HOLD_MS] on the key in the corner closes it. The keys show for a while
 * after a tap, and are small and apart, so that a stray touch rarely finds one. The next video follows by
 * itself; after the last one the player waits.
 *
 * It starts with [first] of [videos]; what comes and goes among them later is not looked at. [positions], by
 * path, is where each was left.
 */
@Composable
internal fun PhonePlayerScreen(videos: List<PhoneVideo>, first: PhoneVideo, player: VideoPlayer, positions: MutableMap<String, Long>, onTick: () -> Unit, onClose: () -> Unit) {
    val row = remember { videos.filter { it.folder == first.folder && it.playable }.ifEmpty { listOf(first) } }
    var at by remember { mutableIntStateOf(row.indexOfFirst { it.path == first.path }.coerceAtLeast(0)) }
    /** The last one has played to its end. */
    var over by remember { mutableStateOf(false) }
    val playing by player.playing.collectAsState()

    var keysShown by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) }
    var touching by remember { mutableStateOf(false) }
    var hintShown by remember { mutableStateOf(false) }
    LaunchedEffect(keysShown, touches, touching) {
        if (keysShown && !touching) {
            delay(KEYS_SHOWN_MS)
            keysShown = false
            hintShown = false
        }
    }

    fun open() {
        over = false
        val path = row[at].path
        player.open(path, positions[path] ?: 0) {
            positions.remove(path)
            if (at < row.lastIndex) {
                at++
                open()
            } else {
                over = true
                keysShown = true
            }
        }
    }
    fun leave() {
        if (!over) positions[row[at].path] = player.positionMs
    }
    fun jump(to: Int) {
        onTick()
        leave()
        at = to
        open()
    }
    DisposableEffect(player) {
        open()
        onDispose { player.close() }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .testTag("phone_player")
            // Sees every touch before the keys do, without taking it from them.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        touching = event.changes.any { it.pressed }
                        // Not every event: a change on the screen makes one too, and counting that would change the screen.
                        if (event.changes.any { it.changedToDown() }) touches++
                    }
                }
            },
    ) {
        player.Picture(Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { keysShown = true } })
        AnimatedVisibility(keysShown, Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()) {
            // A touch counts only on what is seen: small targets are otherwise widened to 48 dp.
            val exact = LocalViewConfiguration.current.let { remember(it) { ExactTargets(it) } }
            CompositionLocalProvider(LocalViewConfiguration provides exact) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(EDGE)) {
                    Row(Modifier.align(Alignment.TopStart), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CloseKey(onTap = { hintShown = true }) {
                            onTick()
                            leave()
                            onClose()
                        }
                        if (hintShown) {
                            BasicText(
                                stringResource(Res.string.hold_to_close),
                                Modifier.clip(CircleShape).background(KeyGround).padding(horizontal = 14.dp, vertical = 8.dp).testTag("own_close_hint"),
                                style = textStyle(16f, FontWeight.SemiBold, Color.White),
                            )
                        }
                    }
                    Row(Modifier.align(Alignment.BottomCenter), horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
                        Key("own_prev", Glyph.Previous, stringResource(Res.string.previous_video), enabled = at > 0) { jump(at - 1) }
                        Key("own_playpause", if (playing) Glyph.Pause else Glyph.Play, stringResource(if (playing) Res.string.pause else Res.string.play)) {
                            onTick()
                            when {
                                over -> open()
                                playing -> player.pause()
                                else -> player.play()
                            }
                        }
                        Key("own_next", Glyph.Next, stringResource(Res.string.next_video), enabled = at < row.lastIndex) { jump(at + 1) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Key(tag: String, glyph: Glyph, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .testTag(tag)
            .size(KEY_SIZE)
            .clip(CircleShape)
            .background(KeyGround)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, Color.White, 20.dp, Modifier.alpha(if (enabled) 1f else 0.35f)) }
}

/** Closes after [CLOSE_HOLD_MS] under one finger that stays on it; a ring fills meanwhile. Less than that is a tap. */
@Composable
private fun CloseKey(onTap: () -> Unit, onHeld: () -> Unit) {
    /** Counts the presses, so that a quick second one starts anew; [NOT_HELD] in between. */
    var held by remember { mutableIntStateOf(NOT_HELD) }
    val ring = remember { Animatable(0f) }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnHeld by rememberUpdatedState(onHeld)
    LaunchedEffect(held) {
        ring.snapTo(0f)
        if (held != NOT_HELD) {
            launch { ring.animateTo(1f, tween(CLOSE_HOLD_MS.toInt(), easing = LinearEasing)) }
            delay(CLOSE_HOLD_MS)
            currentOnHeld()
        }
    }
    val description = stringResource(Res.string.hold_to_close)
    Box(
        Modifier
            .testTag("own_close")
            .size(KEY_SIZE)
            .clip(CircleShape)
            .background(KeyGround)
            .pointerInput(Unit) {
                var presses = NOT_HELD
                awaitEachGesture {
                    awaitFirstDown()
                    held = ++presses
                    val up = waitForUpOrCancellation()
                    held = NOT_HELD
                    if (up != null) currentOnTap()
                }
            }
            .drawBehind {
                val stroke = 3.dp.toPx()
                drawArc(
                    Color.White, startAngle = -90f, sweepAngle = 360f * ring.value, useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            .semantics {
                role = Role.Button
                contentDescription = description
                onLongClick { currentOnHeld(); true } // VoiceOver
            },
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(Glyph.Cross, Color.White, 18.dp) }
}

private class ExactTargets(system: ViewConfiguration) : ViewConfiguration by system {
    override val minimumTouchTargetSize = DpSize.Zero
}

internal const val CLOSE_HOLD_MS = 3_000L
private const val NOT_HELD = 0
private const val KEYS_SHOWN_MS = 4_000L
private val KEY_SIZE = 40.dp
private val KEY_GAP = 32.dp
private val EDGE = 14.dp
private val KeyGround = Color.Black.copy(alpha = 0.5f)
