package app.backseat.remote.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import app.backseat.remote.resources.Res
import app.backseat.remote.resources.rubik_bold
import app.backseat.remote.resources.rubik_medium
import app.backseat.remote.resources.rubik_semibold
import org.jetbrains.compose.resources.Font

/** The "Daylight" colour tokens; one set for light and one for dark, chosen by the system setting. */
@Immutable
data class BackseatColors(
    val ground: Color,
    val ink: Color,
    val muted: Color,
    val card: Color,
    val key: Color,
    val edge: Color,
    /** The edge of a key on a card. */
    val edge2: Color,
    val track: Color,
    val segOff: Color,
    val segOn: Color,
    /** A key that is switched on: the inverse fill. */
    val onBg: Color,
    val onEdge: Color,
    val onFg: Color,
    val playEdge: Color,
    val media: Color,
    val chipBg: Color,
    val chipFg: Color,
    val ok: Color,
    /** The logo's seat stroke and play triangle. */
    val seat: Color,
    val tri: Color,
    /** Disabled keys. */
    val offKey: Color,
    val offEdge: Color,
    val offFg: Color,
    val offPlay: Color,
    val offPlayEdge: Color,
    val offPlayFg: Color,
    val warn: Color,
)

/** Amber: only for play/pause and the "Playing" mark. */
val Amber = Color(0xFFFFC53D)

/** What is drawn on amber, in both themes. */
val OnAmber = Color(0xFF14171C)

val LightColors = BackseatColors(
    ground = Color(0xFFF7F3E8), ink = Color(0xFF14171C), muted = Color(0xFF555B69), card = Color(0xFFEDE6D5),
    key = Color(0xFFFFFFFF), edge = Color(0xFFD9D0BA), edge2 = Color(0xFFD0C6AE), track = Color(0xFFE0D8C4),
    segOff = Color(0xFFD6CDB8), segOn = Color(0xFF14171C), onBg = Color(0xFF14171C), onEdge = Color(0xFF000000),
    onFg = Color(0xFFF7F3E8), playEdge = Color(0xFFD49A12), media = Color(0xFFE8E0CE), chipBg = Color(0xFFFFFFFF),
    chipFg = Color(0xFF14171C), ok = Color(0xFF2E9B57), seat = Color(0xFF14171C), tri = Color(0xFFE0A100),
    offKey = Color(0xFFF1ECDF), offEdge = Color(0xFFE3DCCB), offFg = Color(0xFF8E8876), offPlay = Color(0xFFF3DFA6),
    offPlayEdge = Color(0xFFE2CB8B), offPlayFg = Color(0xFF8A7440), warn = Color(0xFFB4530A),
)

val DarkColors = BackseatColors(
    ground = Color(0xFF14171C), ink = Color(0xFFF7F3E8), muted = Color(0xFFB9C0CC), card = Color(0xFF1D2129),
    key = Color(0xFF2C313B), edge = Color(0xFF0B0D10), edge2 = Color(0xFF0B0D10), track = Color(0xFF2C313B),
    segOff = Color(0xFF3A404B), segOn = Color(0xFFF7F3E8), onBg = Color(0xFFF7F3E8), onEdge = Color(0xFFBDB7A6),
    onFg = Color(0xFF14171C), playEdge = Color(0xFFB8860B), media = Color(0xFF1D2129), chipBg = Color(0xFF14171C),
    chipFg = Color(0xFFF7F3E8), ok = Color(0xFF6FD08C), seat = Color(0xFFFFC53D), tri = Color(0xFFF7F3E8),
    offKey = Color(0xFF1D2129), offEdge = Color(0xFF0B0D10), offFg = Color(0xFF7F8794), offPlay = Color(0xFF5E4F24),
    offPlayEdge = Color(0xFF0B0D10), offPlayFg = Color(0xFFB9A56B), warn = Color(0xFFFFB454),
)

fun backseatColors(dark: Boolean): BackseatColors = if (dark) DarkColors else LightColors

/** Light unless a [BackseatTheme] says otherwise, so a screen shown on its own (tests) is light. */
internal val LocalColors = staticCompositionLocalOf { LightColors }

/** The app's colours: light or dark as the system is set ([dark]); there is no switch in the app. */
@Composable
fun BackseatTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalColors provides backseatColors(dark), content = content)
}

internal val colors: BackseatColors
    @Composable get() = LocalColors.current

/** Rubik 500 / 600 / 700, bundled (static instances of the variable font from google/fonts). */
@Composable
internal fun rubik(): FontFamily {
    val medium = Font(Res.font.rubik_medium, FontWeight.Medium)
    val semiBold = Font(Res.font.rubik_semibold, FontWeight.SemiBold)
    val bold = Font(Res.font.rubik_bold, FontWeight.Bold)
    return remember(medium, semiBold, bold) { FontFamily(medium, semiBold, bold) }
}

/** A text style in Rubik; [weight] is 500, 600 or 700. Figures are tabular, so times and levels do not jiggle. */
@Composable
internal fun textStyle(
    size: Float,
    weight: FontWeight,
    color: Color = colors.ink,
    align: TextAlign = TextAlign.Unspecified,
): TextStyle = TextStyle(
    color = color,
    fontSize = size.sp,
    fontWeight = weight,
    fontFamily = rubik(),
    textAlign = align,
    fontFeatureSettings = "tnum",
)
