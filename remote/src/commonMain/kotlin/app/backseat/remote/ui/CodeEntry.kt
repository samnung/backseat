package app.backseat.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.backseat.remote.CodeNote
import app.backseat.remote.resources.Res
import app.backseat.remote.resources.code_again
import app.backseat.remote.resources.code_headline
import app.backseat.remote.resources.code_no_match
import app.backseat.remote.resources.code_not_finished
import app.backseat.remote.resources.code_spoken
import app.backseat.remote.resources.delete
import app.backseat.remote.resources.pairing
import org.jetbrains.compose.resources.stringResource

private const val CODE_DIGITS = 6
private val PLACE_GAP = 8.dp
private val NOTE_GAP = 6.dp // the note's headline to its detail
private val DIGIT_ROWS = listOf("123", "456", "789")

/**
 * The sizes of everything but the keys. On a short screen the keys keep their floor (72 dp) and these
 * give: smaller places, gaps and type, so the headline, the places and both lines of a note still fit.
 */
private class Sizes(
    val place: Dp,
    val gap: Dp, // between the headline, the places and the note, and above the pad
    val padGap: Dp,
    val headline: Float,
    val noteHeadline: Float,
    val noteDetail: Float,
)

private val ROOMY = Sizes(place = 64.dp, gap = 14.dp, padGap = 12.dp, headline = 24f, noteHeadline = 19f, noteDetail = 17f)
private val COMPACT = Sizes(place = 52.dp, gap = 8.dp, padGap = 8.dp, headline = 20f, noteHeadline = 17f, noteDetail = 15f)

@Composable private fun Sizes.headlineStyle() = textStyle(headline, FontWeight.Bold, align = TextAlign.Center)
@Composable private fun Sizes.noteHeadlineStyle() = textStyle(noteHeadline, FontWeight.Bold, colors.warn, TextAlign.Center)
@Composable private fun Sizes.noteDetailStyle() = textStyle(noteDetail, FontWeight.Medium, colors.muted, TextAlign.Center)

/** What [Top] needs in [width]: the longer headline, the places and a two-line note, always, so nothing below moves. */
@Composable
private fun Sizes.topHeight(width: Dp): Dp {
    val text = width - 1.dp // a rounding there can only remove a line, never add one
    // At the normal font scale: the keys keep their size at any scale, and the top scrolls if the text outgrows it.
    val h = rememberTextHeight(stringResource(Res.string.code_headline), headlineStyle(), text, atNormalFontScale = true)
    val note = rememberTextHeight(stringResource(Res.string.code_not_finished), noteHeadlineStyle(), text, atNormalFontScale = true) + NOTE_GAP +
        rememberTextHeight(stringResource(Res.string.code_again), noteDetailStyle(), text, atNormalFontScale = true)
    return h + place + note + gap * 2
}

/**
 * The code the player shows, typed on a pad: six places and the keys `1`..`9`, `0` and delete, with the
 * pad in the lower part so one thumb reaches it. The sixth digit calls [onCode] once. While [busy] (the
 * code is being tried) the places stay filled and the keys do nothing; when [busy] ends the places are
 * empty again, and [note] says why. The digits are shown as they are: the code is on the player's screen.
 * The caller also starts a new entry (a new `key`) after every try, so this never has to see that happen.
 */
@Composable
internal fun CodeEntry(note: CodeNote?, busy: Boolean, onCode: (String) -> Unit, modifier: Modifier = Modifier) {
    var digits by rememberSaveable { mutableStateOf("") }
    var sawBusy by remember { mutableStateOf(false) }
    // A try that ended leaves nothing to correct: type the new code from the start.
    LaunchedEffect(busy) {
        if (busy) sawBusy = true else if (sawBusy) { sawBusy = false; digits = "" }
    }

    val type: (Char) -> Unit = { digit ->
        if (!busy && digits.length < CODE_DIGITS) {
            val next = digits + digit
            digits = next
            if (next.length == CODE_DIGITS) onCode(next)
        }
    }
    val delete: () -> Unit = { if (!busy) digits = digits.dropLast(1) }

    BoxWithConstraints(modifier) {
        val width = maxWidth
        val landscape = width > maxHeight
        if (landscape) {
            // Beside each other: the keys take the whole height, shrinking (88 -> 72 dp) rather than clipping.
            val sizes = ROOMY
            val gap = PAD_GAP_LANDSCAPE
            val rowHeight = ((maxHeight - gap * 3) / 4).coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(sizes.padGap * 2)) {
                Top(sizes, digits, note, busy, (width - sizes.padGap * 2) / 2, Modifier.weight(1f))
                Pad(rowHeight, gap, busy, digits.isNotEmpty(), type, delete, Modifier.weight(1f).verticalScroll(rememberScrollState()))
            }
        } else {
            // The keys come first: at their floor, do the rest fit as they are? If not, they fit smaller.
            val roomy = ROOMY.topHeight(width)
            val compact = COMPACT.topHeight(width)
            val fitsRoomy = roomy + ROOMY.gap + BUTTON_MIN_HEIGHT * 4 + ROOMY.padGap * 3 <= maxHeight
            val sizes = if (fitsRoomy) ROOMY else COMPACT
            val top = if (fitsRoomy) roomy else compact
            val rowHeight = ((maxHeight - top - sizes.gap - sizes.padGap * 3) / 4).coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(sizes.gap)) {
                // Scrolls by itself only at a very large font, so the keys never move.
                Top(sizes, digits, note, busy, width, Modifier.weight(1f))
                Pad(rowHeight, sizes.padGap, busy, digits.isNotEmpty(), type, delete, Modifier)
            }
        }
    }
}

private val PAD_GAP_LANDSCAPE = 8.dp // the height is short there

/** The headline, the six places, and under them the note of the last try. */
@Composable
private fun Top(sizes: Sizes, digits: String, note: CodeNote?, busy: Boolean, width: Dp, modifier: Modifier) {
    // Room for the longer headline always, so the places do not jump when "Pairing…" replaces it.
    val headlineHeight = rememberTextHeight(stringResource(Res.string.code_headline), sizes.headlineStyle(), width - 1.dp)
    Column(
        modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(sizes.gap),
    ) {
        BasicText(
            stringResource(if (busy) Res.string.pairing else Res.string.code_headline),
            Modifier.fillMaxWidth().heightIn(min = headlineHeight).testTag("code_headline").semantics { liveRegion = LiveRegionMode.Polite },
            style = sizes.headlineStyle(),
        )
        Places(digits, busy, sizes.place)
        if (note != null) {
            Column(
                Modifier.fillMaxWidth().testTag("code_note").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(NOTE_GAP),
            ) {
                val headline = stringResource(if (note == CodeNote.NoMatch) Res.string.code_no_match else Res.string.code_not_finished)
                BasicText(headline, Modifier.fillMaxWidth().testTag("code_note_headline"), style = sizes.noteHeadlineStyle())
                BasicText(stringResource(Res.string.code_again), Modifier.fillMaxWidth().testTag("code_note_detail"), style = sizes.noteDetailStyle())
            }
        }
    }
}

/** Six places, spoken as one thing: how many are in, and the digits exactly as they are drawn. */
@Composable
private fun Places(digits: String, busy: Boolean, height: Dp) {
    val c = colors
    val spoken = stringResource(Res.string.code_spoken, digits.length, CODE_DIGITS) + if (digits.isEmpty()) "" else ": " + digits.toList().joinToString(" ")
    Row(
        Modifier.fillMaxWidth().testTag("code_places").clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(PLACE_GAP),
    ) {
        for (i in 0 until CODE_DIGITS) {
            val next = i == digits.length && !busy // where the next digit goes
            val shape = RoundedCornerShape(16.dp)
            Box(
                Modifier.weight(1f).height(height).clip(shape).background(c.card)
                    .border(if (next) 3.dp else 2.dp, if (next) c.ink else c.edge, shape),
                contentAlignment = Alignment.Center,
            ) {
                if (i < digits.length) Label(digits[i].toString(), c.ink, 32f, minSize = 18f, modifier = Modifier.padding(horizontal = 2.dp))
            }
        }
    }
}

/** `1`..`9`, then `0` and delete under them, in rows of [rowHeight]. */
@Composable
private fun Pad(rowHeight: Dp, gap: Dp, busy: Boolean, canDelete: Boolean, type: (Char) -> Unit, delete: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        for (row in DIGIT_ROWS) {
            Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                for (digit in row) DigitKey(digit, !busy, type, Modifier.weight(1f))
            }
        }
        Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Spacer(Modifier.weight(1f))
            DigitKey('0', !busy, type, Modifier.weight(1f))
            BigButton("key_delete", Modifier.weight(1f).fillMaxHeight(), stringResource(Res.string.delete), enabled = !busy && canDelete, radius = 20.dp, onClick = delete) {
                GlyphIcon(Glyph.Backspace, it, 32.dp)
            }
        }
    }
}

@Composable
private fun DigitKey(digit: Char, enabled: Boolean, type: (Char) -> Unit, modifier: Modifier) {
    BigButton("key_$digit", modifier.fillMaxHeight(), digit.toString(), enabled, radius = 20.dp, onClick = { type(digit) }) {
        Label(digit.toString(), it, 32f, minSize = 20f)
    }
}
