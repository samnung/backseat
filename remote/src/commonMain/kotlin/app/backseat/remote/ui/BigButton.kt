package app.backseat.remote.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val BUTTON_HEIGHT = 88.dp
internal val BUTTON_MIN_HEIGHT = 72.dp

/** The solid lower edge of a key, inside its bounds: the face sinks onto it while pressed. */
internal val KEY_EDGE = 4.dp

/** What a key is: a plain one, one on a card (a darker edge), or play/pause (amber). */
internal enum class KeyKind { Plain, OnCard, Play }

@Immutable
internal data class KeyColors(val face: Color, val edge: Color, val content: Color)

/**
 * Disabled wins over on, and on over the kind. A disabled key on a card takes the ground for its face:
 * in dark the disabled face is the card's own colour and the key would vanish.
 */
internal fun BackseatColors.keyColors(kind: KeyKind, enabled: Boolean, on: Boolean): KeyColors = when {
    !enabled && kind == KeyKind.Play -> KeyColors(offPlay, offPlayEdge, offPlayFg)
    !enabled && kind == KeyKind.OnCard -> KeyColors(ground, offEdge, offFg)
    !enabled -> KeyColors(offKey, offEdge, offFg)
    on -> KeyColors(onBg, onEdge, onFg)
    kind == KeyKind.Play -> KeyColors(Amber, playEdge, OnAmber)
    kind == KeyKind.OnCard -> KeyColors(key, edge2, ink)
    else -> KeyColors(key, edge, ink)
}

/** Centred text in Rubik, shrinking to fit (down to [minSize]) rather than wrapping or clipping. */
@Composable
internal fun Label(
    text: String,
    color: Color = colors.ink,
    size: Float = 20f,
    weight: FontWeight = FontWeight.Bold,
    modifier: Modifier = Modifier,
    minSize: Float = size,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = textStyle(size, weight, color, TextAlign.Center),
        maxLines = if (minSize < size) 1 else Int.MAX_VALUE,
        overflow = if (minSize < size) TextOverflow.Ellipsis else TextOverflow.Clip,
        autoSize = if (minSize < size) TextAutoSize.StepBased(minSize.sp, size.sp, 1.sp) else null,
    )
}

/**
 * A big press target: a filled key with a solid lower edge, like a physical key, that sinks onto its
 * edge while pressed. [on] is a state that is switched on (the inverse fill); disabled keys use the
 * dimmed colours and ignore presses. [content] receives the colour to draw in.
 */
@Composable
internal fun BigButton(
    tag: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    on: Boolean = false,
    kind: KeyKind = KeyKind.Plain,
    radius: Dp = 24.dp,
    edgeHeight: Dp = KEY_EDGE,
    onClick: () -> Unit,
    content: @Composable (Color) -> Unit,
) {
    val c = colors.keyColors(kind, enabled, on)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = modifier
            .drawBehind {
                val edge = edgeHeight.toPx()
                val r = CornerRadius(radius.toPx())
                val face = Size(size.width, size.height - edge)
                drawRoundRect(c.edge, Offset(0f, edge), face, r)
                drawRoundRect(c.face, Offset(0f, if (pressed && enabled) edge else 0f), face, r)
            }
            .testTag(tag)
            .semantics(mergeDescendants = true) { if (description != null) contentDescription = description }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        propagateMinConstraints = true, // a key with only a minimum height still centres its content
    ) {
        Box(
            Modifier.fillMaxSize().padding(bottom = edgeHeight)
                .graphicsLayer { translationY = if (pressed && enabled) edgeHeight.toPx() else 0f },
            contentAlignment = Alignment.Center,
        ) { content(c.content) }
    }
}
