package app.carapp.remote.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val BUTTON_HEIGHT = 88.dp
internal val ButtonFill = Color(0xFF2A2A2A)
internal val ButtonBorder = Color.White

/** Every button label is at least this big. */
internal val LABEL_SP = 20.sp

@Composable
internal fun Label(text: String, color: Color = Color.White, size: Float = 20f, bold: Boolean = true, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Center,
        ),
    )
}

/**
 * A big press target. [filled] is `null` for a plain button, `true` for a state that is on (white
 * fill) and `false` for one that is off (outline only). Disabled buttons are dimmed and ignore
 * presses. [content] receives the colour to draw in.
 */
@Composable
internal fun BigButton(
    tag: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    filled: Boolean? = null,
    onClick: () -> Unit,
    content: @Composable (Color) -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    val on = filled == true
    val contentColor = if (on) Color.Black else Color.White
    Box(
        modifier = modifier
            .heightIn(min = BUTTON_HEIGHT)
            .alpha(if (enabled) 1f else 0.35f)
            .background(if (on) Color.White else ButtonFill, shape)
            .border(BorderStroke(3.dp, ButtonBorder), shape)
            .testTag(tag)
            .semantics(mergeDescendants = true) { if (description != null) contentDescription = description }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content(contentColor) }
}

internal enum class Glyph { Play, Pause, Previous, Next }

/** Drawn icons, so nothing is bundled or downloaded. */
@Composable
internal fun GlyphIcon(glyph: Glyph, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(44.dp)) {
        when (glyph) {
            Glyph.Play -> triangle(color, left = size.width * 0.22f, right = size.width * 0.86f, pointsRight = true)
            Glyph.Pause -> {
                val w = size.width * 0.22f
                drawRoundBar(color, size.width * 0.20f, w)
                drawRoundBar(color, size.width * 0.58f, w)
            }
            Glyph.Next -> {
                triangle(color, left = size.width * 0.10f, right = size.width * 0.70f, pointsRight = true)
                drawRect(color, Offset(size.width * 0.74f, size.height * 0.16f), Size(size.width * 0.14f, size.height * 0.68f))
            }
            Glyph.Previous -> {
                triangle(color, left = size.width * 0.30f, right = size.width * 0.90f, pointsRight = false)
                drawRect(color, Offset(size.width * 0.12f, size.height * 0.16f), Size(size.width * 0.14f, size.height * 0.68f))
            }
        }
    }
}

private fun DrawScope.drawRoundBar(color: Color, x: Float, w: Float) =
    drawRect(color, Offset(x, size.height * 0.14f), Size(w, size.height * 0.72f))

private fun DrawScope.triangle(color: Color, left: Float, right: Float, pointsRight: Boolean) {
    val top = size.height * 0.14f
    val bottom = size.height * 0.86f
    val path = Path().apply {
        if (pointsRight) {
            moveTo(left, top); lineTo(right, size.height / 2); lineTo(left, bottom)
        } else {
            moveTo(right, top); lineTo(left, size.height / 2); lineTo(right, bottom)
        }
        close()
    }
    drawPath(path, color)
}
