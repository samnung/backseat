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

private const val CODE_DIGITS = 6
private val PAD_GAP = 12.dp // between keys, both ways
private val PAD_GAP_LANDSCAPE = 8.dp // the height is short there
private val PLACE_GAP = 8.dp
private val PLACE_HEIGHT = 64.dp
private val SECTION_GAP = 14.dp // headline, places and note
private val TOP_MIN = 200.dp // what the headline, places and a note need; the keys get the rest
private val DIGIT_ROWS = listOf("123", "456", "789")

/**
 * The code the player shows, typed on a pad: six places and the keys `1`..`9`, `0` and delete, with the
 * pad in the lower half so one thumb reaches it. The sixth digit calls [onCode] once. While [busy] (the
 * code is being tried) the places stay filled and the keys do nothing; when [busy] ends the places are
 * empty again, and [note] says why. The digits are shown as they are: the code is on the player's screen.
 */
@Composable
internal fun CodeEntry(note: CodeNote?, busy: Boolean, onCode: (String) -> Unit, modifier: Modifier = Modifier) {
    var digits by remember { mutableStateOf("") }
    // A try that ended (or never started) leaves nothing to correct: type the new code from the start.
    LaunchedEffect(busy) { if (!busy) digits = "" }

    val type: (Char) -> Unit = { digit ->
        if (!busy && digits.length < CODE_DIGITS) {
            val next = digits + digit
            digits = next
            if (next.length == CODE_DIGITS) onCode(next)
        }
    }
    val delete: () -> Unit = { if (!busy) digits = digits.dropLast(1) }

    BoxWithConstraints(modifier) {
        val landscape = maxWidth > maxHeight
        val topWidth = if (landscape) (maxWidth - PAD_GAP * 2) / 2 else maxWidth
        val top = @Composable { modifier: Modifier -> Top(digits, note, busy, topWidth, modifier) }
        if (landscape) {
            // Beside each other: the keys take the whole height, shrinking (88 -> 72 dp) rather than clipping.
            val rowHeight = ((maxHeight - PAD_GAP_LANDSCAPE * 3) / 4).coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(PAD_GAP * 2)) {
                top(Modifier.weight(1f))
                Pad(rowHeight, PAD_GAP_LANDSCAPE, busy, digits.isNotEmpty(), type, delete, Modifier.weight(1f).verticalScroll(rememberScrollState()))
            }
        } else {
            val rowHeight = ((maxHeight - TOP_MIN - PAD_GAP * 3) / 4).coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(SECTION_GAP)) {
                // Scrolls by itself at a very large font, so the keys never move.
                top(Modifier.weight(1f))
                Pad(rowHeight, PAD_GAP, busy, digits.isNotEmpty(), type, delete, Modifier)
            }
        }
    }
}

/** The headline, the six places, and under them the note of the last try; nothing below moves when it comes. */
@Composable
private fun Top(digits: String, note: CodeNote?, busy: Boolean, width: Dp, modifier: Modifier) {
    // Room for the longer headline always, so the places do not jump when "Pairing…" replaces it.
    val headlineHeight = rememberTextHeight(CODE_HEADLINE, headlineStyle(), width)
    Column(
        modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SECTION_GAP),
    ) {
        BasicText(
            if (busy) PAIRING_HEADLINE else CODE_HEADLINE,
            Modifier.fillMaxWidth().heightIn(min = headlineHeight).testTag("code_headline").semantics { liveRegion = LiveRegionMode.Polite },
            style = headlineStyle(),
        )
        Places(digits, busy)
        if (note != null) {
            Column(
                Modifier.fillMaxWidth().testTag("code_note").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val headline = if (note == CodeNote.NoMatch) NO_MATCH_HEADLINE else NOT_FINISHED_HEADLINE
                BasicText(headline, Modifier.fillMaxWidth().testTag("code_note_headline"), style = noteHeadlineStyle())
                BasicText(CODE_AGAIN_DETAIL, Modifier.fillMaxWidth().testTag("code_note_detail"), style = detailStyle())
            }
        }
    }
}

@Composable private fun noteHeadlineStyle() = textStyle(19f, FontWeight.Bold, colors.warn, TextAlign.Center)

/** Six places, spoken as one thing: how many are in, and the digits exactly as they are drawn. */
@Composable
private fun Places(digits: String, busy: Boolean) {
    val c = colors
    val spoken = "Code, ${digits.length} of $CODE_DIGITS digits entered" + if (digits.isEmpty()) "" else ": " + digits.toList().joinToString(" ")
    Row(
        Modifier.fillMaxWidth().testTag("code_places").clearAndSetSemantics { contentDescription = spoken },
        horizontalArrangement = Arrangement.spacedBy(PLACE_GAP),
    ) {
        for (i in 0 until CODE_DIGITS) {
            val next = i == digits.length && !busy // where the next digit goes
            val shape = RoundedCornerShape(16.dp)
            Box(
                Modifier.weight(1f).height(PLACE_HEIGHT).clip(shape).background(c.card)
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
            BigButton("key_delete", Modifier.weight(1f).fillMaxHeight(), "Delete", enabled = !busy && canDelete, radius = 20.dp, onClick = delete) {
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
