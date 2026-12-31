package app.backseat.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp

/**
 * An icon on a 24 x 24 grid, drawn from SVG path data (the mock-ups' own), so nothing is bundled or
 * downloaded and no icon library is needed. [stroke] is in grid units; `null` fills the paths.
 */
internal class Glyph private constructor(data: List<String>, val stroke: Float?) {
    private val paths: List<Path> by lazy { data.map { PathParser().parsePathString(it).toPath() } }

    fun draw(scope: DrawScope, color: Color) = with(scope) {
        scale(size.width / GRID, size.height / GRID, pivot = Offset.Zero) {
            val style = stroke?.let { Stroke(it, cap = StrokeCap.Round, join = StrokeJoin.Round) } ?: Fill
            for (p in paths) drawPath(p, color, style = style)
        }
    }

    companion object {
        private const val GRID = 24f

        private fun filled(vararg d: String) = Glyph(d.toList(), null)
        private fun stroked(width: Float, vararg d: String) = Glyph(d.toList(), width)

        val Minus = stroked(2.8f, "M5 12h14")
        val Plus = stroked(2.8f, "M5 12h14M12 5v14")
        val Pause = filled(rrect(5.5f, 4f, 4.5f, 16f, 1.4f), rrect(14f, 4f, 4.5f, 16f, 1.4f))
        val Play = filled("M7 4.9v14.2a1 1 0 0 0 1.53.85l11.1-7.1a1 1 0 0 0 0-1.7L8.53 4.05A1 1 0 0 0 7 4.9z")
        val Previous = filled(
            rrect(4.5f, 5f, 3f, 14f, 1f),
            "M19 5.6v12.8a.8.8 0 0 1-1.2.7L9 12.7a.8.8 0 0 1 0-1.4l8.8-6.4a.8.8 0 0 1 1.2.7z",
        )
        val Next = filled(
            rrect(16.5f, 5f, 3f, 14f, 1f),
            "M5 5.6v12.8a.8.8 0 0 0 1.2.7L15 12.7a.8.8 0 0 0 0-1.4L6.2 4.9A.8.8 0 0 0 5 5.6z",
        )
        val Lock = stroked(2.2f, rrect(5f, 10.5f, 14f, 10f, 2.4f), "M8 10.5V8a4 4 0 0 1 8 0v2.5")
        val Moon = stroked(2.2f, "M20 14.2A8 8 0 1 1 9.8 4a6.4 6.4 0 0 0 10.2 10.2z")
        val Volume = stroked(2f, "M4 9.5v5h3.5L12 18.5v-13L7.5 9.5z", "M16 9a4.5 4.5 0 0 1 0 6")
        val Sun = stroked(
            2f, circle(12f, 12f, 3.6f),
            "M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6l1.5 1.5M16.9 16.9l1.5 1.5M5.6 18.4l1.5-1.5M16.9 7.1l1.5-1.5",
        )
        val List = stroked(2.2f, rrect(3.5f, 5f, 6f, 5f, 1.2f), rrect(3.5f, 14f, 6f, 5f, 1.2f), "M13 7.5h7.5M13 16.5h7.5")
        val Camera = stroked(2f, "M4 8h3l2-2.5h6L17 8h3v11H4z", circle(12f, 13f, 3.4f))
        val Eye = stroked(2f, "M2.8 12C5 8 8.3 6 12 6s7 2 9.2 6C19 16 15.7 18 12 18s-7-2-9.2-6z", circle(12f, 12f, 2.6f))
        val Ear = stroked(2f, "M7 9.2a5 5 0 0 1 10 0c0 3.8-3.6 4.6-3.6 7.6a2.9 2.9 0 0 1-5.4 1.4", "M10 9.6a2 2 0 0 1 4 0c0 1.7-2 2-2 3.6")
        val Hourglass = stroked(2f, "M7 4h10M7 20h10", "M8 4c0 4.5 8 5 8 8s-8 3.5-8 8", "M16 4c0 4.5-8 5-8 8s8 3.5 8 8")
        val NoSignal = stroked(2f, "M4 9.5a12 12 0 0 1 16 0M7 13a7.5 7.5 0 0 1 10 0", circle(12f, 17f, 1.2f), "M4 4l16 16")
        val Bluetooth = stroked(2f, "M6.5 7.5l11 9L12 21V3l5.5 4.5-11 9")
        val Phone = stroked(2f, rrect(7f, 3f, 10f, 18f, 2.4f), "M11 17.5h2")
        val Backspace = stroked(2.2f, "M9 6h10a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H9l-6-6z", "M12.5 9.5l5 5M17.5 9.5l-5 5")
        val Back = stroked(2.6f, "M14.5 5.5L8 12l6.5 6.5")
        val Cross = stroked(2.4f, "M6.5 6.5l11 11M17.5 6.5l-11 11")
        val Check = stroked(2.6f, "M5 12.5l4.5 4.5L19 7.5")

        /** The battery's outline and terminal; [BatteryIcon] adds the fill and the bolt. */
        val BatteryBody = stroked(1.8f, rrect(1.5f, 6.5f, 19f, 11f, 2.8f))
        val BatteryTip = filled(rrect(21.6f, 9.6f, 1.8f, 4.8f, 0.9f))
        private const val BOLT = "M12.6 4.6L7.2 12.9h3.7l-1 6.5 5.4-8.3h-3.7z"
        val Bolt = filled(BOLT)
        /** Drawn in the ground's colour under [Bolt], so the bolt stands out of the fill. */
        val BoltHalo = stroked(2.4f, BOLT)

        /** The brand mark: a seat and a play triangle. */
        val LogoSeat = stroked(3.4f, "M6 5l1.5 13H17")
        val LogoTriangle = filled("M12 7.5v6l5.2-3z")
        val LogoTriangleEdge = stroked(1.2f, "M12 7.5v6l5.2-3z")

        private fun rrect(x: Float, y: Float, w: Float, h: Float, r: Float) =
            "M${x + r} ${y}H${x + w - r}A$r $r 0 0 1 ${x + w} ${y + r}V${y + h - r}A$r $r 0 0 1 ${x + w - r} ${y + h}" +
                "H${x + r}A$r $r 0 0 1 $x ${y + h - r}V${y + r}A$r $r 0 0 1 ${x + r} ${y}Z"

        private fun circle(cx: Float, cy: Float, r: Float) =
            "M${cx - r} ${cy}A$r $r 0 1 0 ${cx + r} ${cy}A$r $r 0 1 0 ${cx - r} ${cy}Z"
    }
}

@Composable
internal fun GlyphIcon(glyph: Glyph, color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) { glyph.draw(this, color) }
}

/**
 * A battery on the same 24 x 24 grid: the outline filled as far as [percent] (0 to 100), in [color], with a
 * bolt while [charging], cut out of the fill with [ground] (the colour behind the icon).
 */
@Composable
internal fun BatteryIcon(percent: Int, charging: Boolean, color: Color, ground: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val unit = this.size.width / 24f
        Glyph.BatteryBody.draw(this, color)
        Glyph.BatteryTip.draw(this, color)
        // Inside the outline, with a gap: x 3.6 to 18.4, y 8.6 to 15.4.
        val fraction = percent.coerceIn(0, 100) / 100f
        if (fraction > 0f) {
            drawRoundRect(
                color,
                topLeft = Offset(3.6f * unit, 8.6f * unit),
                size = Size(14.8f * fraction * unit, 6.8f * unit),
                cornerRadius = CornerRadius(1.2f * unit),
            )
        }
        if (charging) {
            Glyph.BoltHalo.draw(this, ground)
            Glyph.Bolt.draw(this, color)
        }
    }
}

/** The logo mark in the theme's colours. */
@Composable
internal fun LogoMark(size: Dp, modifier: Modifier = Modifier) {
    val c = colors
    Canvas(modifier.size(size)) {
        Glyph.LogoSeat.draw(this, c.seat)
        Glyph.LogoTriangle.draw(this, c.tri)
        Glyph.LogoTriangleEdge.draw(this, c.tri)
    }
}
