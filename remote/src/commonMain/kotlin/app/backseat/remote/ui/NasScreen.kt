package app.backseat.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasShow
import app.backseat.protocol.NasStatus
import app.backseat.protocol.NasWait
import app.backseat.remote.nas.NasUi
import app.backseat.remote.resources.*
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** What the screen can ask for; one haptic tick each is the caller's. */
internal interface NasActions {
    fun signIn(address: String, share: String, user: String, password: String)
    fun look(path: String)
    fun choose()
    fun stopChoosing()
    fun want(show: String, wanted: Boolean)
    fun forget()
}

/**
 * The shows the player fetches from the NAS by itself: signing in, choosing the folder with the shows, and
 * then a box to tick at each show.
 */
@Composable
internal fun NasScreen(ui: NasUi, actions: NasActions, onBack: () -> Unit) {
    val c = colors
    val status = ui.status
    val choosing = status?.address != null && ui.at != null
    Column(
        Modifier.fillMaxSize().background(c.ground).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenHeader(stringResource(if (choosing) Res.string.nas_where else Res.string.nas_title), onBack)
        LazyColumn(Modifier.fillMaxSize().testTag("nas"), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
            if (ui.lost) item(key = "lost") { Line("nas_lost", stringResource(Res.string.nas_lost), warns = true) }
            when {
                status == null -> if (!ui.lost) item(key = "asking") { Line("nas_asking", stringResource(Res.string.nas_asking)) }
                status.address == null -> item(key = "sign_in") { SignIn(ui, actions) }
                choosing -> folders(ui, status, actions)
                else -> shows(status, actions)
            }
        }
    }
}

@Composable
private fun Line(tag: String, text: String, warns: Boolean = false) =
    BasicText(text, Modifier.padding(horizontal = 4.dp).testTag(tag), style = textStyle(16f, FontWeight.SemiBold, if (warns) colors.warn else colors.muted))

@Composable
private fun problemWords(problem: NasProblem) = stringResource(
    when (problem) {
        NasProblem.NotFound -> Res.string.nas_not_found
        NasProblem.Refused -> Res.string.nas_refused
        NasProblem.NoFolder -> Res.string.nas_no_folder
        NasProblem.Another -> Res.string.nas_another
        NasProblem.Trouble -> Res.string.nas_trouble
    },
)

// --- Signing in ---

@Composable
private fun SignIn(ui: NasUi, actions: NasActions) {
    val c = colors
    var address by remember { mutableStateOf("") }
    var share by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") } // only for as long as this is on the screen
    val ready = !ui.signingIn && address.isNotBlank() && share.isNotBlank() && user.isBlank() == password.isEmpty()
    var asGuest by remember { mutableStateOf(false) } // the last try
    val focus = LocalFocusManager.current
    val go = {
        if (ready) {
            focus.clearFocus() // puts the keyboard away: the answer comes under it
            asGuest = password.isEmpty()
            actions.signIn(address.trim(), share.trim(), user.trim(), password)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BasicText(stringResource(Res.string.nas_intro), Modifier.padding(horizontal = 4.dp), style = textStyle(16f, FontWeight.Medium, c.muted))
        val places = ui.places
        Line("nas_places", stringResource(if (places == null) Res.string.nas_searching else if (places.isEmpty()) Res.string.nas_none_found else Res.string.nas_found))
        for (place in places.orEmpty()) {
            BigButton("nas_place_${place.name}", Modifier.fillMaxWidth().heightIn(min = KEY), on = address == place.address, radius = 16.dp, onClick = { address = place.address }) { ink ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(place.name, Modifier.weight(1f).testTag("nas_name"), style = textStyle(18f, FontWeight.SemiBold, ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    BasicText(place.address, style = textStyle(15f, FontWeight.Medium, ink), maxLines = 1)
                }
            }
        }
        Field("nas_address", stringResource(Res.string.nas_address), address, KeyboardType.Uri) { address = it }
        Field("nas_share", stringResource(Res.string.nas_share), share) { share = it }
        Line("nas_open", stringResource(Res.string.nas_open))
        Field("nas_user", stringResource(Res.string.nas_user), user) { user = it }
        Field("nas_password", stringResource(Res.string.nas_password), password, KeyboardType.Password, onDone = go) { password = it }
        ui.problem?.let { Line("nas_problem", if (it == NasProblem.Refused && asGuest) stringResource(Res.string.nas_wants_user) else problemWords(it), warns = true) }
        Row(Modifier.fillMaxWidth()) {
            Key("nas_sign_in", stringResource(if (ui.signingIn) Res.string.nas_signing_in else Res.string.nas_sign_in), enabled = ready) { go() }
        }
        BasicText(stringResource(Res.string.nas_advice), Modifier.padding(horizontal = 4.dp), style = textStyle(15f, FontWeight.Medium, c.muted))
    }
}

@Composable
private fun Field(tag: String, name: String, value: String, type: KeyboardType = KeyboardType.Text, onDone: (() -> Unit)? = null, onChange: (String) -> Unit) {
    val c = colors
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(name, Modifier.padding(horizontal = 4.dp), style = textStyle(15f, FontWeight.SemiBold, c.muted))
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = name },
            singleLine = true, textStyle = textStyle(18f, FontWeight.Medium), cursorBrush = SolidColor(c.ink),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = type, imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done),
            keyboardActions = if (onDone == null) KeyboardActions.Default else KeyboardActions(onDone = { onDone() }),
            visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else VisualTransformation.None,
            decorationBox = { field ->
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.card).padding(horizontal = 14.dp, vertical = 13.dp)) { field() }
            },
        )
    }
}

// --- Where the shows are ---

private fun LazyListScope.folders(ui: NasUi, status: NasStatus, actions: NasActions) {
    val at = ui.at.orEmpty()
    item(key = "hint") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicText(stringResource(Res.string.nas_where_hint), Modifier.padding(horizontal = 4.dp), style = textStyle(16f, FontWeight.Medium, colors.muted))
            BasicText((listOf(status.share) + at.split('/').filter { it.isNotEmpty() }).joinToString(" / "), Modifier.padding(horizontal = 4.dp).testTag("nas_path"), style = textStyle(18f, FontWeight.Bold))
            Row {
                Key("nas_use", stringResource(Res.string.nas_use), enabled = !ui.folders.isNullOrEmpty(), on = !ui.folders.isNullOrEmpty()) { actions.choose() }
            }
            if (status.root != null) Row { Key("nas_keep_folder", stringResource(Res.string.keep)) { actions.stopChoosing() } }
            val problem = ui.problem
            when {
                problem != null -> Line("nas_problem", problemWords(problem), warns = true)
                ui.folders == null -> Line("nas_looking", stringResource(Res.string.nas_looking))
                ui.folders.isEmpty() -> Line("nas_no_folders", stringResource(Res.string.nas_no_folders))
            }
        }
    }
    if (at.isNotEmpty()) item(key = "up") { Row { Key("nas_up", stringResource(Res.string.nas_up)) { actions.look(at.substringBeforeLast('/', "")) } } }
    items(ui.folders.orEmpty(), key = { "folder_$it" }) { folder ->
        BigButton("nas_folder_$folder", Modifier.fillMaxWidth().heightIn(min = KEY), radius = 16.dp, onClick = { actions.look(if (at.isEmpty()) folder else "$at/$folder") }) { ink ->
            BasicText(folder, Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp).testTag("nas_name"), style = textStyle(18f, FontWeight.SemiBold, ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// --- The shows ---

/** Instead of a detail there may be a [file] on its way. */
internal data class NasWords(val line: String, val detail: String? = null, val warns: Boolean = false, val file: String? = null)

/** How much of all the shows that are ticked is on the player; null when that is not known, or none is. */
internal fun nasProgress(status: NasStatus): Float? {
    val wanted = status.shows.filter { it.wanted }
    val all = wanted.sumOf { it.bytes }
    if (all == 0L || wanted.any { it.videos == null }) return null
    val left = wanted.sumOf { it.leftBytes }
    return ((all - left + status.fetchedBytes).toDouble() / all).toFloat().coerceIn(0f, 1f)
}

/** The player's limit for downloading on its battery. */
private const val HALF = "50\u00a0%"

@Composable
internal fun nasWords(status: NasStatus): NasWords {
    val wanted = status.shows.filter { it.wanted }
    val left = wanted.sumOf { it.leftBytes }
    val problem = status.problem
    val waits = status.wait != null && (wanted.isNotEmpty() || status.shows.isEmpty())
    return when {
        problem != null -> NasWords(problemWords(problem), warns = true)
        status.looking -> NasWords(stringResource(Res.string.nas_looking))
        wanted.isEmpty() && !waits ->
            if (status.shows.isEmpty()) NasWords(stringResource(Res.string.nas_no_shows))
            else NasWords(stringResource(Res.string.nas_tick), stringResource(Res.string.nas_when, HALF))
        status.missingBytes > 0 -> NasWords(stringResource(Res.string.nas_full, formatBytes(status.missingBytes)), warns = true)
        left == 0L && wanted.isNotEmpty() && wanted.none { it.videos == null } -> NasWords(stringResource(Res.string.nas_done), stringResource(Res.string.nas_new))
        status.fetching != null -> NasWords(
            stringResource(Res.string.nas_fetching, status.fetching!!),
            if (status.file == null) stringResource(Res.string.nas_may_close) else null, file = status.file,
        )
        waits -> NasWords(
            stringResource(Res.string.nas_waits),
            when (status.wait!!) {
                NasWait.Busy -> stringResource(Res.string.nas_waits_busy)
                NasWait.Battery -> stringResource(Res.string.nas_waits_battery, HALF)
                NasWait.NoWifi -> stringResource(Res.string.nas_waits_wifi)
                NasWait.Remote -> stringResource(Res.string.nas_waits_remote)
            },
        )
        else -> NasWords(stringResource(Res.string.nas_soon), stringResource(Res.string.nas_may_close))
    }
}

private fun LazyListScope.shows(status: NasStatus, actions: NasActions) {
    item(key = "status") { StatusCard(status) }
    items(status.shows, key = { "show_${it.name}" }) { show -> ShowRow(show, fetching = show.name == status.fetching) { actions.want(show.name, !show.wanted) } }
    item(key = "end") { TheEnd(actions, status) }
}

@Composable
private fun StatusCard(status: NasStatus) {
    val c = colors
    val words = nasWords(status)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card).padding(14.dp).testTag("nas_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(words.line, Modifier.testTag("nas_line"), style = textStyle(18f, FontWeight.SemiBold, if (words.warns) c.warn else c.ink))
        // The bars and the lines keep their room: the rows below must not move away from under a finger that ticks several.
        if (status.shows.isNotEmpty()) {
            val whole = nasProgress(status)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Bar("nas_whole", whole, Modifier.weight(1f).height(10.dp))
                BasicText(whole?.let { "${(it * 100).toInt()}\u00a0%" }.orEmpty(), Modifier.testTag("nas_percent"), style = textStyle(15f, FontWeight.SemiBold))
            }
        }
        if (words.detail != null || status.shows.isNotEmpty()) Box {
            BasicText(words.detail.orEmpty(), Modifier.testTag("nas_detail"), style = textStyle(15f, FontWeight.Medium, c.muted), minLines = 2)
            if (words.file != null) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicText(words.file, Modifier.testTag("nas_file"), style = textStyle(15f, FontWeight.Medium, c.muted), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Bar("nas_file_bar", if (status.fetchingBytes > 0) (status.fetchedBytes.toFloat() / status.fetchingBytes).coerceIn(0f, 1f) else 0f, Modifier.fillMaxWidth().height(4.dp))
            }
        }
        BasicText(stringResource(Res.string.nas_free, formatBytes(status.roomBytes)), style = textStyle(15f, FontWeight.Medium, c.muted))
        // Told before it is full; what fits is fetched all the same.
        val tooMuch = status.shows.filter { it.wanted }.sumOf { it.leftBytes } - status.roomBytes
        if (tooMuch > 0 && status.missingBytes == 0L) {
            BasicText(stringResource(Res.string.nas_wont_fit, formatBytes(tooMuch)), Modifier.testTag("nas_wont_fit"), style = textStyle(15f, FontWeight.SemiBold, c.warn))
        }
    }
}

@Composable
private fun Bar(tag: String, done: Float?, modifier: Modifier) {
    val c = colors
    Canvas(modifier.testTag(tag).then(if (done == null) Modifier else Modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo(done, 0f..1f) })) {
        if (done == null) return@Canvas
        val r = CornerRadius(size.height / 2)
        drawRoundRect(c.segOff, cornerRadius = r)
        if (done > 0) drawRoundRect(c.segOn, size = Size(maxOf(size.height, size.width * done), size.height), cornerRadius = r) // never narrower than its round ends
    }
}

@Composable
private fun ShowRow(show: NasShow, fetching: Boolean, onToggle: () -> Unit) {
    val c = colors
    BigButton(
        "nas_show_${show.name}", Modifier.fillMaxWidth().heightIn(min = 76.dp).semantics { selected = show.wanted },
        enabled = show.videos != 0, radius = 20.dp, edgeHeight = 3.dp, onClick = onToggle,
    ) { ink ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(show.name, Modifier.testTag("nas_name"), style = textStyle(18f, FontWeight.SemiBold, ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                val videos = show.videos
                if (videos != null) BasicText(pluralStringResource(Res.plurals.nas_videos, videos, videos, formatBytes(show.bytes)), style = textStyle(15f, FontWeight.Medium, c.muted))
                val had = when {
                    videos == null || videos == 0 -> null
                    show.have == videos -> stringResource(Res.string.nas_on_player)
                    else -> stringResource(Res.string.nas_have, show.have, videos)
                }
                if (had != null) BasicText(had, Modifier.testTag("nas_have_${show.name}"), style = textStyle(15f, FontWeight.SemiBold, if (fetching) c.ink else c.muted))
            }
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(if (show.wanted) c.onBg else c.segOff).testTag("nas_wanted_${show.name}"),
                contentAlignment = Alignment.Center,
            ) { if (show.wanted) GlyphIcon(Glyph.Check, c.onFg, 20.dp) }
        }
    }
}

@Composable
private fun TheEnd(actions: NasActions, status: NasStatus) {
    val c = colors
    var forgetting by remember { mutableStateOf(false) }
    if (!forgetting) {
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key("nas_other_folder", stringResource(Res.string.nas_other_folder)) { actions.look(status.root.orEmpty()) }
            Key("nas_forget", stringResource(Res.string.nas_forget)) { forgetting = true }
        }
    } else {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicText(stringResource(Res.string.nas_forget_question), style = textStyle(18f, FontWeight.SemiBold))
            BasicText(stringResource(Res.string.nas_forget_detail), style = textStyle(15f, FontWeight.Medium, c.muted))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Key("nas_forget_yes", stringResource(Res.string.nas_forget_yes), kind = KeyKind.OnCard) { actions.forget() }
                Key("nas_forget_no", stringResource(Res.string.keep), kind = KeyKind.OnCard) { forgetting = false }
            }
        }
    }
}

private val KEY = 52.dp

@Composable
private fun RowScope.Key(tag: String, text: String, enabled: Boolean = true, on: Boolean = false, kind: KeyKind = KeyKind.Plain, onClick: () -> Unit) {
    BigButton(tag, Modifier.weight(1f).height(KEY), enabled = enabled, on = on, kind = kind, radius = 16.dp, onClick = onClick) {
        Label(text, it, 17f, FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp), minSize = 12f)
    }
}
