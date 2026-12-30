package app.backseat.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.protocol.SEEK_STEP_MS
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteUiState
import app.backseat.remote.SoundStatus
import app.backseat.remote.Transport
import app.backseat.remote.resources.Res
import app.backseat.remote.resources.back_10
import app.backseat.remote.resources.battery
import app.backseat.remote.resources.battery_charging
import app.backseat.remote.resources.camera
import app.backseat.remote.resources.camera_off
import app.backseat.remote.resources.camera_on
import app.backseat.remote.resources.connected
import app.backseat.remote.resources.episodes_over
import app.backseat.remote.resources.forward_10
import app.backseat.remote.resources.hotspot_hint
import app.backseat.remote.resources.light
import app.backseat.remote.resources.light_down
import app.backseat.remote.resources.light_up
import app.backseat.remote.resources.limit
import app.backseat.remote.resources.limit_after
import app.backseat.remote.resources.limit_left
import app.backseat.remote.resources.limit_none
import app.backseat.remote.resources.limit_this
import app.backseat.remote.resources.lock
import app.backseat.remote.resources.lock_off
import app.backseat.remote.resources.lock_on
import app.backseat.remote.resources.locked
import app.backseat.remote.resources.next_video
import app.backseat.remote.resources.night
import app.backseat.remote.resources.night_off
import app.backseat.remote.resources.night_on
import app.backseat.remote.resources.no_picture_bluetooth
import app.backseat.remote.resources.no_picture_bluetooth_detail
import app.backseat.remote.resources.no_sound
import app.backseat.remote.resources.not_connected
import app.backseat.remote.resources.nothing_playing
import app.backseat.remote.resources.pair_detail
import app.backseat.remote.resources.pair_headline
import app.backseat.remote.resources.pause
import app.backseat.remote.resources.phone_muted
import app.backseat.remote.resources.play
import app.backseat.remote.resources.previous_video
import app.backseat.remote.resources.searching
import app.backseat.remote.resources.sleep
import app.backseat.remote.resources.sleep_off
import app.backseat.remote.resources.sleep_on
import app.backseat.remote.resources.sleeping
import app.backseat.remote.resources.sound
import app.backseat.remote.resources.sound_off
import app.backseat.remote.resources.sound_on
import app.backseat.remote.resources.sound_on_lost
import app.backseat.remote.resources.sound_on_muted
import app.backseat.remote.resources.update_both
import app.backseat.remote.resources.videos
import app.backseat.remote.resources.volume
import app.backseat.remote.resources.volume_down
import app.backseat.remote.resources.volume_up
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** What the Limit key steps through, after "no limit" and before it again. */
private val LIMITS = listOf(1, 2, 3, 5)

/** The limit after [now]: the next larger step, so a count that has run down goes on from where it is. */
internal fun nextLimit(now: Int?): Int? = LIMITS.firstOrNull { it > (now ?: 0) }

/** At this level or below, and not charging, the player's battery is shown in the warning colour. */
internal const val BATTERY_LOW_PERCENT = 20

internal fun batteryWarns(percent: Int, charging: Boolean): Boolean = !charging && percent <= BATTERY_LOW_PERCENT

@Composable
internal fun batteryDescription(percent: Int, charging: Boolean): String =
    stringResource(if (charging) Res.string.battery_charging else Res.string.battery, percent)

private val H_PAD = 16.dp
private val V_PAD = 8.dp
private val GAP = 10.dp // between the parts, top to bottom
private val KEY_GAP = 12.dp // between keys side by side
private val COLUMN_GAP = 16.dp // landscape: between the two columns
private const val LEFT_SHARE = 0.42f // landscape: the picture's column
private val MIN_TOP_AREA = 56.dp
private const val PORTRAIT_ROWS = 4 // play/seek, the cards' keys, navigation, Videos
private const val RIGHT_ROWS = 3 // landscape: play/seek, the cards' keys, navigation
private val HEADER_MIN = 28.dp
private val LOGO = 22.dp
private val LOGO_GAP = 8.dp // logo to name
private val HEADER_GAP = 12.dp // before the battery and before the status, at least
private val STATUS_DOT = 10.dp
private val STATUS_DOT_GAP = 8.dp
private val BATTERY_GLYPH = 24.dp
private val BATTERY_GAP = 4.dp // glyph to number
private const val BRAND_SP = 19f
private const val BRAND_MIN_SP = 15f // the name shrinks this far for the battery, then goes
private val TITLE_GAP = 8.dp
private val BAR = 10.dp
private val CARD_PAD = 12.dp
private val CARD_GAP = 8.dp // label to meter
private val METER = 10.dp
private val METER_GAP = 10.dp // meter to keys
private val MESSAGE_PAD = 16.dp
private val MESSAGE_GAP = 6.dp
private val MESSAGE_ICON = 40.dp
private val CHIP = 44.dp
private val CHIP_PAD = 12.dp
private val CHIP_SIDE = 14.dp // inside a chip, left and right
private val CHIP_GLYPH = 22.dp
private val CHIP_GAP = 8.dp // glyph to word, and between two chips at least
private val CHIP_ROOM = CHIP + CHIP_PAD // under a message, for the Sound chip
private val TWO_CHIPS = CHIP * 2 + CHIP_PAD * 2 + 4.dp // a picture this high has a chip in the corner over another
private const val VOLUME_SEGMENTS_UNKNOWN = 15
private const val MAX_SEGMENTS = 20 // above this the meter is one bar

/** `m:ss`, or `h:mm:ss` from one hour. */
internal fun formatTime(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val ss = (total % 60).toString().padStart(2, '0')
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$ss" else "$m:$ss"
}

@Composable
private fun statusWord(ui: RemoteUiState): String = when (ui.status) {
    ConnectionStatus.Connected -> if (ui.transport == Transport.Bluetooth) "Bluetooth" else stringResource(Res.string.connected)
    // With a pairing hint the word stays "Not connected", even while Wi-Fi is still being looked for.
    ConnectionStatus.Searching -> stringResource(if (ui.pairing != null) Res.string.not_connected else Res.string.searching)
    ConnectionStatus.NotConnected, ConnectionStatus.VersionMismatch -> stringResource(Res.string.not_connected)
}

/** The picture area's message: [glyph] over it, in the warning colour when [warn]. */
private class Message(val headline: String, val detail: String?, val glyph: Glyph = Glyph.NoSignal, val warn: Boolean = true)

@Composable
private fun messageFor(ui: RemoteUiState): Message? = when (ui.status) {
    ConnectionStatus.Connected ->
        if (ui.transport == Transport.Bluetooth) Message(stringResource(Res.string.no_picture_bluetooth), stringResource(Res.string.no_picture_bluetooth_detail), Glyph.Bluetooth, warn = false) else null
    ConnectionStatus.Searching, ConnectionStatus.NotConnected -> when (ui.pairing) {
        PairingHint.PairThisPhone -> Message(stringResource(Res.string.pair_headline), stringResource(Res.string.pair_detail), Glyph.Phone)
        // The code entry takes the place of the controls, not of the picture area's message.
        PairingHint.EnterCode, PairingHint.Pairing -> null
        null -> Message(stringResource(Res.string.not_connected), stringResource(Res.string.hotspot_hint))
    }
    ConnectionStatus.VersionMismatch -> Message(stringResource(Res.string.update_both), null)
}

// Type, as in the mock-ups.
@Composable private fun brandStyle() = textStyle(BRAND_SP, FontWeight.Bold)
@Composable private fun statusStyle() = textStyle(15f, FontWeight.Medium, colors.muted)
@Composable private fun titleStyle() = textStyle(21f, FontWeight.Bold)
@Composable private fun timeStyle() = textStyle(16f, FontWeight.Medium, colors.muted)
@Composable private fun cardLabelStyle() = textStyle(16f, FontWeight.SemiBold)
@Composable private fun headlineStyle() = textStyle(24f, FontWeight.Bold, align = TextAlign.Center)
@Composable private fun detailStyle() = textStyle(17f, FontWeight.Medium, colors.muted, TextAlign.Center)

/**
 * Height of [text] laid out in [width] (unbounded without), in this platform's font and text size, so
 * the layout arithmetic counts what the text really needs and nothing can be clipped.
 */
@Composable
internal fun rememberTextHeight(
    text: String,
    style: TextStyle,
    width: Dp? = null,
    maxLines: Int = Int.MAX_VALUE,
    atNormalFontScale: Boolean = false,
): Dp {
    val measurer = rememberTextMeasurer()
    val system = LocalDensity.current
    val density = if (atNormalFontScale) Density(system.density, 1f) else system
    return remember(text, style, width, maxLines, density, measurer) {
        val constraints = if (width == null) Constraints() else Constraints(maxWidth = with(density) { width.roundToPx() }.coerceAtLeast(1))
        val laidOut = measurer.measure(text, style, maxLines = maxLines, constraints = constraints, density = density)
        with(density) { laidOut.size.height.toDp() }
    }
}

/** The message's text block (headline and hint), without padding or icon. */
@Composable
private fun rememberMessageHeight(message: Message?, width: Dp): Dp {
    if (message == null) return 0.dp
    // A little narrower than the real width: a rounding there can only remove a line, never add one.
    val textWidth = width - MESSAGE_PAD * 2 - 1.dp
    val headline = rememberTextHeight(message.headline, headlineStyle(), textWidth)
    val detail = message.detail?.let { rememberTextHeight(it, detailStyle(), textWidth) + MESSAGE_GAP } ?: 0.dp
    return headline + detail
}

/**
 * The driving screen. Shows only what [ui] says; a press calls [onCommand] and nothing else changes.
 * [thumbs] supplies the current video's thumbnail for the picture area (none without it). While the
 * player takes a code, [onCode] gets the six digits (see [CodeEntry]). [sound] is this phone's own
 * setting, not the player's: null where there is no speaker for it. Once on, its key stays whatever the
 * connection does, so a phone that beeps can always be silenced.
 */
@Composable
fun MainScreen(
    ui: RemoteUiState,
    cameraFrame: ByteArray?,
    onCommand: (Command) -> Unit,
    onVideos: () -> Unit,
    thumbs: Thumbs? = null,
    onCode: (String) -> Unit = {},
    sound: SoundStatus? = null,
    onSound: (Boolean) -> Unit = {},
    /** This phone has videos of its own to show, so Videos works without a player too. */
    ownVideos: Boolean = false,
) {
    val connected = ui.status == ConnectionStatus.Connected
    // Not connected, and the player takes a code: the entry stands in for the controls, the header stays.
    val codeEntry = !connected && (ui.pairing == PairingHint.EnterCode || ui.pairing == PairingHint.Pairing)
    val player = ui.player.takeIf { connected }
    // No picture of any kind over Bluetooth: the picture area holds the message, and a tap does nothing.
    val pictures = connected && ui.transport == Transport.WiFi
    // Only with the camera on: a frame the view model has not cleared yet never outlives what the Android reports.
    val cameraOn = pictures && player?.cameraOn == true
    val frame = cameraFrame.takeIf { cameraOn }
    val soundShown = sound?.takeIf { it != SoundStatus.Off || (pictures && player?.soundAvailable == true) }
    val c = colors

    BoxWithConstraints(Modifier.fillMaxSize().background(c.ground).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val landscape = maxWidth > maxHeight
        // The parts whose height comes from their text are measured, so the arithmetic below is exact.
        val headerHeight = max(HEADER_MIN, max(rememberTextHeight("Ag", brandStyle(), maxLines = 1), rememberTextHeight("Ag", statusStyle(), maxLines = 1)))
        val titleHeight = max(rememberTextHeight("Ag", titleStyle(), maxLines = 1), rememberTextHeight("Ag", timeStyle(), maxLines = 1)) + TITLE_GAP + BAR
        val labelHeight = max(20.dp, rememberTextHeight("Ag", cardLabelStyle(), maxLines = 1))
        val cardExtra = CARD_PAD * 2 + labelHeight + CARD_GAP + METER + METER_GAP // a card is this and its keys
        val pictureWidth = if (landscape) (maxWidth - H_PAD * 2 - COLUMN_GAP) * LEFT_SHARE else maxWidth - H_PAD * 2
        val leftFixed = V_PAD * 2 + headerHeight + titleHeight + GAP * 3 // landscape: the left column but its picture and key
        val fixed = V_PAD * 2 + headerHeight + titleHeight + cardExtra + GAP * 6 // portrait: all but the picture and the keys
        val mostTop = maxHeight - if (landscape) leftFixed + BUTTON_MIN_HEIGHT else fixed + BUTTON_MIN_HEIGHT * PORTRAIT_ROWS
        /** The episodes left, wrapped as null also says something: no limit. Null where the player knows no limit. */
        val episodes = player?.takeIf { it.limitsEpisodes }?.let { Episodes(it.episodesLeft) }
        val chipRoom = if (soundShown != null || episodes != null) CHIP_ROOM else 0.dp
        // On a small phone the hint gives way to the Sound key: a phone that beeps must be easy to silence.
        val message = messageFor(ui).let { full ->
            val tooHigh = rememberMessageHeight(full, pictureWidth) + chipRoom + MESSAGE_PAD * 2 > mostTop
            if (full != null && chipRoom > 0.dp && tooHigh) Message(full.headline, null, full.glyph, full.warn) else full
        }
        val messageHeight = rememberMessageHeight(message, pictureWidth) + chipRoom
        val minTop = if (message != null) max(MIN_TOP_AREA, messageHeight + MESSAGE_PAD * 2) else MIN_TOP_AREA

        // The battery only while connected (player is null otherwise) and only with a known level.
        val battery = player?.batteryPercent?.coerceIn(0, 100)
        val header = @Composable { Header(statusWord(ui), connected, battery, player?.charging == true, headerHeight) }
        val picture: @Composable (Modifier, Dp) -> Unit = { modifier, height ->
            PictureArea(
                message = message,
                // The icon only where it fits above the text; the arithmetic counts the text alone.
                messageIcon = height >= messageHeight + MESSAGE_PAD * 2 + MESSAGE_ICON + MESSAGE_GAP,
                videoId = player?.videoId,
                thumbs = thumbs,
                cameraFrame = frame,
                cameraOn = cameraOn,
                enabled = pictures && player != null,
                onTap = { player?.let { onCommand(Command.SetCamera(!it.cameraOn)) } },
                night = player?.night?.takeIf { cameraOn && player.nightAvailable },
                onNight = { player?.let { onCommand(Command.SetNight(!it.night)) } },
                sound = soundShown,
                onSound = onSound,
                episodes = episodes,
                onEpisodes = { episodes?.let { onCommand(Command.SetEpisodeLimit(nextLimit(it.left))) } },
                compact = (soundShown != null || episodes != null) && height < TWO_CHIPS,
                width = pictureWidth,
                modifier = modifier,
            )
        }
        val title = @Composable { TitleBlock(player, titleHeight) }
        val videos: @Composable (Dp) -> Unit = { rowHeight ->
            val videosWord = stringResource(Res.string.videos)
            BigButton("btn_videos", Modifier.fillMaxWidth().height(rowHeight), videosWord, enabled = connected || ownVideos, radius = 20.dp, onClick = onVideos) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlyphIcon(Glyph.List, it, 24.dp)
                    Label(videosWord, it, 19f, FontWeight.SemiBold)
                }
            }
        }

        if (codeEntry) {
            Column(Modifier.fillMaxSize().padding(horizontal = H_PAD, vertical = V_PAD), verticalArrangement = Arrangement.spacedBy(GAP)) {
                header()
                if (soundShown != null) SoundChip(soundShown, onSound, words = true)
                // Every finished try is a new entry: empty, whatever states were or were not seen in between.
                key(ui.codeTries) {
                    CodeEntry(ui.codeNote, busy = ui.pairing == PairingHint.Pairing, onCode = onCode, modifier = Modifier.weight(1f).fillMaxWidth())
                }
            }
        } else if (landscape) {
            // Picture, title and Videos on the left; the control rows have a column of their own on the
            // right. The rows shrink (88 -> 72 dp) rather than scroll; the camera changes nothing here.
            val rightFit = (maxHeight - V_PAD * 2 - GAP * (RIGHT_ROWS - 1) - cardExtra) / RIGHT_ROWS
            val fit = min(rightFit, maxHeight - leftFixed - minTop)
            val rowHeight = fit.coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            val needsScroll = fit < BUTTON_MIN_HEIGHT
            val contentHeight = max(leftFixed + minTop + rowHeight, V_PAD * 2 + GAP * (RIGHT_ROWS - 1) + cardExtra + rowHeight * RIGHT_ROWS)
            val topHeight = ((if (needsScroll) contentHeight else maxHeight) - leftFixed - rowHeight).coerceAtLeast(minTop)
            Row(
                Modifier.fillMaxWidth()
                    .then(
                        if (needsScroll) Modifier.verticalScroll(rememberScrollState()).height(contentHeight)
                        else Modifier.fillMaxHeight(),
                    )
                    .padding(horizontal = H_PAD, vertical = V_PAD),
                horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP),
            ) {
                Column(Modifier.weight(LEFT_SHARE).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(GAP)) {
                    header()
                    picture(Modifier.weight(1f).heightIn(min = minTop).fillMaxWidth(), topHeight)
                    title()
                    videos(rowHeight)
                }
                Column(Modifier.weight(1f - LEFT_SHARE).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
                    Controls(player, onCommand, rowHeight, labelHeight)
                }
            }
        } else {
            // Four rows of keys share what the other parts leave, keeping at least minTop for the picture
            // (and the message in it); they shrink (88 -> 72 dp) rather than scroll.
            val fit = (maxHeight - fixed - minTop) / PORTRAIT_ROWS
            // With the camera on (as the Android reports it, not whether a frame is in), the rows give the
            // picture all they can: their floor. Following the frames would make them jump at every stall.
            val rowHeight = if (cameraOn) BUTTON_MIN_HEIGHT else fit.coerceIn(BUTTON_MIN_HEIGHT, BUTTON_HEIGHT)
            val needsScroll = fit < BUTTON_MIN_HEIGHT
            val topHeight = (maxHeight - fixed - rowHeight * PORTRAIT_ROWS).coerceAtLeast(minTop)
            Column(
                Modifier.fillMaxSize().then(if (needsScroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(horizontal = H_PAD, vertical = V_PAD),
                verticalArrangement = Arrangement.spacedBy(GAP),
            ) {
                header()
                picture(Modifier.fillMaxWidth().height(topHeight), topHeight)
                title()
                Controls(player, onCommand, rowHeight, labelHeight)
                videos(rowHeight)
            }
        }
    }
}

/** Width of [text] on one line, in this platform's font and text size, rounded up to whole pixels. */
@Composable
private fun rememberTextWidth(text: String, style: TextStyle): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(text, style, density, measurer) {
        val laidOut = measurer.measure(text, style, softWrap = false, maxLines = 1)
        with(density) { laidOut.size.width.toDp() }
    }
}

/**
 * Logo mark and name; on the right the player's battery ([percent], null when unknown or not connected),
 * then the connection's dot and word. The word and the battery's glyph are never cut short: when room
 * runs out the name gives way first (it shrinks, down to [BRAND_MIN_SP], then goes), then the battery's number.
 */
@Composable
private fun Header(status: String, connected: Boolean, percent: Int?, charging: Boolean, height: Dp) {
    val c = colors
    BoxWithConstraints(Modifier.fillMaxWidth().height(height).testTag("header")) {
        // The arithmetic uses the texts' measured widths; 1 dp to spare covers any rounding in the layout.
        val statusWidth = STATUS_DOT + STATUS_DOT_GAP + rememberTextWidth(status, statusStyle())
        val nameWidth = LOGO_GAP + rememberTextWidth("Backseat", brandStyle().copy(fontSize = BRAND_MIN_SP.sp))
        val number = percent?.let { "$it%" }
        val numberWidth = number?.let { BATTERY_GAP + rememberTextWidth(it, statusStyle()) } ?: 0.dp
        val glyphWidth = if (percent != null) BATTERY_GLYPH + HEADER_GAP else 0.dp
        val fixed = LOGO + glyphWidth + HEADER_GAP + statusWidth + 1.dp
        val showNumber = number != null && fixed + numberWidth <= maxWidth
        val showName = fixed + (if (showNumber) numberWidth else 0.dp) + nameWidth <= maxWidth

        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            LogoMark(LOGO)
            // Takes what the parts on the right leave (they are measured first), keeping a gap before the battery.
            Box(Modifier.weight(1f).padding(start = LOGO_GAP, end = if (percent != null) HEADER_GAP else 0.dp)) {
                if (showName) {
                    BasicText(
                        "Backseat", Modifier.width(IntrinsicSize.Max).testTag("brand_name"), style = brandStyle(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(BRAND_MIN_SP.sp, BRAND_SP.sp, 1.sp),
                    )
                }
            }
            if (percent != null) {
                PlayerBattery(percent, charging, if (showNumber) number else null)
            }
            Spacer(Modifier.width(HEADER_GAP))
            Row(Modifier.testTag("status_box"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(STATUS_DOT_GAP)) {
                Box(Modifier.size(STATUS_DOT).background(if (connected) c.ok else c.warn, CircleShape))
                // One line at its own width, never cut short.
                BasicText(status, Modifier.width(IntrinsicSize.Max).testTag("status_line"), style = statusStyle(), softWrap = false, maxLines = 1)
            }
        }
    }
}

/**
 * The player's battery: the glyph, filled as far as [percent], with a bolt while [charging]; then [number]
 * unless there is no room for it. In the muted colour, or the warning colour when low and not charging.
 */
@Composable
private fun PlayerBattery(percent: Int, charging: Boolean, number: String?) {
    val c = colors
    val color = if (batteryWarns(percent, charging)) c.warn else c.muted
    val description = batteryDescription(percent, charging)
    Row(
        Modifier.testTag("player_battery").semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BATTERY_GAP),
    ) {
        BatteryIcon(percent, charging, color, c.ground, BATTERY_GLYPH, Modifier.testTag("player_battery_glyph"))
        if (number != null) {
            BasicText(number, Modifier.width(IntrinsicSize.Max).testTag("player_battery_level"), style = statusStyle().copy(color = color), softWrap = false, maxLines = 1)
        }
    }
}

/** Three rows of controls (play/seek, the volume and light cards, navigation); emitted into the caller's column. */
@Composable
private fun Controls(player: PlayerState?, onCommand: (Command) -> Unit, rowHeight: Dp, labelHeight: Dp) {
    val enabled = player != null
    val loaded = player?.videoId != null
    val gap = Arrangement.spacedBy(KEY_GAP)

    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = gap) {
        BigButton("btn_back10", Modifier.weight(1f).fillMaxHeight(), stringResource(Res.string.back_10), enabled && loaded,
            onClick = { onCommand(Command.SeekBy(-SEEK_STEP_MS)) }) { Label("−10", it, 28f, minSize = 18f) }
        // With nothing loaded too: the Android then resumes the last video (spec 6.5).
        val playing = player?.playing == true
        BigButton("btn_playpause", Modifier.weight(1.5f).fillMaxHeight(), stringResource(if (playing) Res.string.pause else Res.string.play),
            enabled, kind = KeyKind.Play, onClick = { onCommand(Command.TogglePlay) }) {
            GlyphIcon(if (playing) Glyph.Pause else Glyph.Play, it, 44.dp)
        }
        BigButton("btn_fwd10", Modifier.weight(1f).fillMaxHeight(), stringResource(Res.string.forward_10), enabled && loaded,
            onClick = { onCommand(Command.SeekBy(SEEK_STEP_MS)) }) { Label("+10", it, 28f, minSize = 18f) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
        val volumeMax = player?.volumeMax?.takeIf { it > 0 }
        LevelCard(
            "vol", stringResource(Res.string.volume), stringResource(Res.string.volume_down), stringResource(Res.string.volume_up), Glyph.Volume, enabled, player?.volume, volumeMax, volumeMax ?: VOLUME_SEGMENTS_UNKNOWN,
            rowHeight, labelHeight,
            down = { onCommand(Command.VolumeStep(-1)) }, up = { onCommand(Command.VolumeStep(1)) },
        )
        LevelCard(
            "bright", stringResource(Res.string.light), stringResource(Res.string.light_down), stringResource(Res.string.light_up), Glyph.Sun, enabled, player?.brightness, BRIGHTNESS_MAX, BRIGHTNESS_MAX,
            rowHeight, labelHeight,
            down = { onCommand(Command.BrightnessStep(-1)) }, up = { onCommand(Command.BrightnessStep(1)) },
        )
    }
    Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = gap) {
        BigButton("btn_prev", Modifier.weight(1f).fillMaxHeight(), stringResource(Res.string.previous_video), enabled && loaded, radius = 22.dp,
            onClick = { onCommand(Command.Previous) }) { GlyphIcon(Glyph.Previous, it, 32.dp) }
        BigButton("btn_next", Modifier.weight(1f).fillMaxHeight(), stringResource(Res.string.next_video), enabled && loaded, radius = 22.dp,
            onClick = { onCommand(Command.Next) }) { GlyphIcon(Glyph.Next, it, 32.dp) }
        val locked = player?.locked == true
        // Off while sleeping: Sleep holds the lock and restores the one from before, so a press could
        // only change what is restored, with nothing to show for it.
        BigButton("btn_lock", Modifier.weight(1f).fillMaxHeight(), stringResource(if (locked) Res.string.lock_on else Res.string.lock_off), enabled && !player.sleeping,
            on = locked, radius = 22.dp, onClick = { player?.let { onCommand(Command.SetLock(!it.locked)) } }) {
            IconWord(Glyph.Lock, stringResource(if (locked) Res.string.locked else Res.string.lock), it)
        }
        val sleeping = player?.sleeping == true
        BigButton("btn_sleep", Modifier.weight(1f).fillMaxHeight(), stringResource(if (sleeping) Res.string.sleep_on else Res.string.sleep_off), enabled,
            on = sleeping, radius = 22.dp, onClick = { player?.let { onCommand(Command.SetSleep(!it.sleeping)) } }) {
            IconWord(Glyph.Moon, stringResource(if (sleeping) Res.string.sleeping else Res.string.sleep), it)
        }
    }
}

@Composable
private fun IconWord(glyph: Glyph, word: String, color: Color) {
    Column(Modifier.padding(horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        GlyphIcon(glyph, color, 24.dp)
        Label(word, color, 15f, FontWeight.SemiBold, minSize = 10f)
    }
}

/**
 * A card with its label, level (`7 / 15`, a dash when there is none), a segment meter and the − / + keys,
 * which are as tall as the other rows of keys.
 */
@Composable
private fun RowScope.LevelCard(
    key: String,
    name: String,
    downName: String,
    upName: String,
    icon: Glyph,
    enabled: Boolean,
    level: Int?,
    max: Int?,
    segments: Int,
    rowHeight: Dp,
    labelHeight: Dp,
    down: () -> Unit,
    up: () -> Unit,
) {
    val c = colors
    Column(
        Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(c.card).padding(CARD_PAD),
    ) {
        Row(
            Modifier.fillMaxWidth().height(labelHeight).testTag("level_$key").semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(icon, c.ink, 20.dp)
            Spacer(Modifier.width(6.dp))
            BasicText(
                name, Modifier.weight(1f), style = cardLabelStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                autoSize = TextAutoSize.StepBased(11.sp, 16.sp, 1.sp),
            )
            val value = if (level != null && max != null) "$level / $max" else "–"
            BasicText(value, Modifier.padding(start = 4.dp), style = cardLabelStyle(), maxLines = 1)
        }
        Spacer(Modifier.height(CARD_GAP))
        Meter(if (enabled) level ?: 0 else 0, segments)
        Spacer(Modifier.height(METER_GAP))
        Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton("btn_${key}_down", Modifier.weight(1f).fillMaxHeight(), downName, enabled, kind = KeyKind.OnCard,
                radius = 18.dp, onClick = down) { GlyphIcon(Glyph.Minus, it, 26.dp) }
            BigButton("btn_${key}_up", Modifier.weight(1f).fillMaxHeight(), upName, enabled, kind = KeyKind.OnCard,
                radius = 18.dp, onClick = up) { GlyphIcon(Glyph.Plus, it, 26.dp) }
        }
    }
}

/** [filled] of [segments] lit; with very many steps one continuous bar instead. */
@Composable
private fun Meter(filled: Int, segments: Int) {
    val c = colors
    Canvas(Modifier.fillMaxWidth().height(METER)) {
        val r = CornerRadius(3.dp.toPx())
        if (segments in 1..MAX_SEGMENTS) {
            val gap = 3.dp.toPx()
            val w = (size.width - gap * (segments - 1)) / segments
            for (i in 0 until segments) {
                drawRoundRect(if (i < filled) c.segOn else c.segOff, Offset(i * (w + gap), 0f), Size(w, size.height), r)
            }
        } else {
            drawRoundRect(c.segOff, cornerRadius = r)
            val f = if (segments > 0) (filled.toFloat() / segments).coerceIn(0f, 1f) else 0f
            if (f > 0f) drawRoundRect(c.segOn, size = Size(size.width * f, size.height), cornerRadius = r)
        }
    }
}

/**
 * The camera picture, the video's thumbnail, or (not connected) the message. A tap anywhere turns the
 * camera on or off; the Camera chip in the corner does the same, visibly. The Night chip is there while
 * [night] is known: with the camera on, and one that has a night setting. The Sound chip is there while
 * [sound] is known, over a message too. In a [compact] area the chips are one row, and
 * three of them lose their words, all but a Sound chip that warns.
 */
@Composable
private fun PictureArea(
    message: Message?,
    messageIcon: Boolean,
    videoId: String?,
    thumbs: Thumbs?,
    cameraFrame: ByteArray?,
    cameraOn: Boolean,
    enabled: Boolean,
    onTap: () -> Unit,
    night: Boolean?,
    onNight: () -> Unit,
    sound: SoundStatus?,
    onSound: (Boolean) -> Unit,
    episodes: Episodes?,
    onEpisodes: () -> Unit,
    compact: Boolean,
    width: Dp,
    modifier: Modifier,
) {
    val c = colors
    // In a compact area all chips stand in one row: with more than two there is no room for their words.
    val words = !compact || message != null || listOfNotNull(night, sound, episodes).size <= 1
    // Keyed by the video: a new video starts without a picture, never with the previous one's.
    // Not fetched at all under a message (over Bluetooth there is no thumbnail to fetch).
    val thumb = if (message == null && thumbs != null && videoId != null) key(videoId) { rememberThumb(thumbs, videoId) } else null
    Box(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .background(if (message != null) c.card else c.media)
            .testTag("top_area")
            .clickable(enabled = enabled, role = Role.Button, onClick = onTap), // over any picture too
        contentAlignment = Alignment.Center,
    ) {
        if (message != null) {
            StatusMessage(message, messageIcon, Modifier.padding(bottom = if (sound != null || episodes != null) CHIP_ROOM else 0.dp))
        } else {
            val video = @Composable { VideoPicture(thumb) }
            // Until the first frame has decoded, the video's thumbnail stays.
            if (cameraFrame != null) CameraView(cameraFrame, Modifier.fillMaxSize(), placeholder = video) else video()
        }
        // Two chips side by side: where the language's words do not fit, the right one of the bottom pair and
        // the left one of the top pair go without. A Sound key that warns always keeps its words.
        val limitWords = words && (sound == null || episodes == null || chipWidth(soundWord(sound)) + chipWidth(episodesWord(episodes.left)) + CHIP_PAD * 2 + CHIP_GAP <= width)
        // What the Limit key leaves it, even without a word: a longer warning is written smaller.
        val soundRoom = if (episodes == null || compact) null else {
            width - CHIP_PAD * 2 - CHIP_GAP - chipWidth(if (limitWords) episodesWord(episodes.left) else episodes.left?.toString().orEmpty())
        }
        val nightWords = words && chipWidth(stringResource(Res.string.night)) + chipWidth(stringResource(Res.string.camera)) + CHIP_PAD * 2 + CHIP_GAP <= width
        val chips = PictureChips(
            night = night?.takeIf { enabled && message == null }?.let {
                { modifier: Modifier -> PictureChip("btn_night", stringResource(Res.string.night), Glyph.Eye, it, stringResource(if (it) Res.string.night_on else Res.string.night_off), onNight, modifier, nightWords) }
            },
            camera = if (!enabled || message != null) null else {
                { modifier: Modifier -> PictureChip("btn_camera", stringResource(Res.string.camera), Glyph.Camera, cameraOn, stringResource(if (cameraOn) Res.string.camera_on else Res.string.camera_off), onTap, modifier, words) }
            },
            sound = sound?.let { { modifier: Modifier -> SoundChip(it, onSound, words, modifier, soundRoom) } },
            episodes = episodes?.let { { modifier: Modifier -> EpisodesChip(it.left, onEpisodes, limitWords, modifier) } },
        )
        if (compact && message == null) {
            // One row along the top.
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(CHIP_PAD), horizontalArrangement = Arrangement.SpaceBetween) {
                for (chip in listOfNotNull(chips.night, chips.sound, chips.episodes, chips.camera)) chip(Modifier)
            }
        } else {
            // A corner each, over the picture's black sides where there are any: the child is in the middle.
            val corner = Modifier.padding(CHIP_PAD)
            chips.night?.invoke(corner.align(Alignment.TopStart))
            chips.camera?.invoke(corner.align(Alignment.TopEnd))
            chips.sound?.invoke(corner.align(Alignment.BottomStart))
            chips.episodes?.invoke(corner.align(Alignment.BottomEnd))
        }
    }
}

/** The keys on the picture, each null where it is not there. */
private class PictureChips(
    val night: (@Composable (Modifier) -> Unit)?,
    val camera: (@Composable (Modifier) -> Unit)?,
    val sound: (@Composable (Modifier) -> Unit)?,
    val episodes: (@Composable (Modifier) -> Unit)?,
)

/** How many episodes may still play; [left] is null without a limit. */
private class Episodes(val left: Int?)

/** How wide a chip with [word] is. */
@Composable
private fun chipWidth(word: String): Dp = CHIP_SIDE * 2 + CHIP_GLYPH + CHIP_GAP + rememberTextWidth(word, textStyle(15f, FontWeight.SemiBold))

@Composable
private fun episodesWord(left: Int?): String = if (left == null) stringResource(Res.string.limit) else stringResource(Res.string.limit_left, left)

@Composable
private fun soundWord(sound: SoundStatus): String = when (sound) {
    SoundStatus.Muted -> stringResource(Res.string.phone_muted) // not "volume": the screen shows the player's
    SoundStatus.Lost -> stringResource(Res.string.no_sound)
    SoundStatus.Off, SoundStatus.On -> stringResource(Res.string.sound)
}

/** Without words the count stays: a limit nobody sees would be a surprise. */
@Composable
private fun EpisodesChip(left: Int?, onClick: () -> Unit, words: Boolean, modifier: Modifier) {
    PictureChip(
        "btn_episodes", if (left != null && !words) "$left" else episodesWord(left), Glyph.Hourglass, on = left != null,
        description = when (left) {
            null -> stringResource(Res.string.limit_none)
            1 -> stringResource(Res.string.limit_this)
            else -> pluralStringResource(Res.plurals.limit_after, left, left)
        },
        onClick, modifier, words = words || left != null,
    )
}

/** The thumbnail filling the area (centred, the overflow cut off, as the mock-ups); without one, the logo mark, faint. */
@Composable
private fun VideoPicture(thumb: ImageBitmap?) {
    if (thumb == null) {
        LogoMark(48.dp, Modifier.alpha(0.35f))
    } else {
        Image(thumb, contentDescription = null, Modifier.fillMaxSize().testTag("top_thumb"), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun SoundChip(sound: SoundStatus, onSound: (Boolean) -> Unit, words: Boolean, modifier: Modifier = Modifier, room: Dp? = null) {
    val description = when (sound) {
        SoundStatus.Off -> stringResource(Res.string.sound_off)
        SoundStatus.On -> stringResource(Res.string.sound_on)
        SoundStatus.Muted -> stringResource(Res.string.sound_on_muted)
        SoundStatus.Lost -> stringResource(Res.string.sound_on_lost)
    }
    val trouble = sound == SoundStatus.Muted || sound == SoundStatus.Lost
    PictureChip(
        "btn_sound", soundWord(sound), Glyph.Ear, sound != SoundStatus.Off, description,
        onClick = { onSound(sound == SoundStatus.Off) }, modifier, words || trouble, warn = trouble, room = room?.takeIf { chipWidth(soundWord(sound)) > it },
    )
}

/**
 * A switch on the picture: shows whether it is on (the inverse fill), Camera and Night as the Android
 * reports them; a press toggles it. With [warn] it stands out: it is on, but does not do its work.
 */
@Composable
private fun PictureChip(
    tag: String,
    word: String,
    glyph: Glyph,
    on: Boolean,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier,
    words: Boolean,
    warn: Boolean = false,
    /** Set when the word does not fit at its size: how wide the chip may be. */
    room: Dp? = null,
) {
    val c = colors
    val fg = if (warn) c.ground else if (on) c.onFg else c.chipFg
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Row(
        modifier
            .then(if (room != null) Modifier.widthIn(max = room) else Modifier)
            .height(CHIP)
            .clip(RoundedCornerShape(22.dp))
            .background(
                when {
                    pressed -> if (on) c.onEdge else c.edge
                    warn -> c.warn
                    else -> if (on) c.onBg else c.chipBg
                },
            )
            .testTag(tag)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = CHIP_SIDE),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CHIP_GAP),
    ) {
        GlyphIcon(glyph, fg, CHIP_GLYPH)
        if (words) {
            BasicText(
                word, if (room != null) Modifier.weight(1f, fill = false) else Modifier, style = textStyle(15f, FontWeight.SemiBold, fg), maxLines = 1,
                autoSize = if (room != null) TextAutoSize.StepBased(9.sp, 15.sp, 0.5.sp) else null,
            )
        }
    }
}

@Composable
private fun StatusMessage(message: Message, icon: Boolean, modifier: Modifier) {
    val c = colors
    Column(
        modifier.fillMaxWidth().padding(MESSAGE_PAD).testTag("status_message").semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MESSAGE_GAP),
    ) {
        if (icon) GlyphIcon(message.glyph, if (message.warn) c.warn else c.muted, MESSAGE_ICON)
        BasicText(message.headline, Modifier.fillMaxWidth().testTag("status_headline"), style = headlineStyle())
        if (message.detail != null) BasicText(message.detail, Modifier.fillMaxWidth().testTag("status_detail"), style = detailStyle())
    }
}

/** The title with elapsed / total time, and the progress bar, under the picture. */
@Composable
private fun TitleBlock(player: PlayerState?, height: Dp) {
    val c = colors
    val positionMs = player?.positionMs
    val durationMs = player?.durationMs
    val fraction: Float
    val time: String
    if (positionMs != null && durationMs != null && durationMs > 0) {
        fraction = (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        time = "${formatTime(positionMs)} / ${formatTime(durationMs)}"
    } else {
        fraction = 0f
        time = "–:–– / –:––"
    }
    val title = player?.title
    Column(
        Modifier.fillMaxWidth().height(height).padding(horizontal = 2.dp).testTag("progress").semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(TITLE_GAP),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BasicText(
                title ?: stringResource(if (player?.episodesOver == true) Res.string.episodes_over else Res.string.nothing_playing),
                Modifier.weight(1f).alignByBaseline().testTag("video_title"),
                style = textStyle(21f, FontWeight.Bold, if (title != null) c.ink else c.muted),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(time, Modifier.alignByBaseline(), style = timeStyle(), maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().height(BAR).clip(RoundedCornerShape(BAR / 2)).background(c.track)) {
            if (fraction > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).clip(RoundedCornerShape(BAR / 2)).background(c.ink))
        }
    }
}
