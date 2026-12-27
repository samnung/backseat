package app.backseat.child.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.backseat.child.R
import app.backseat.child.lock.PinAttempts
import kotlinx.coroutines.delay

/**
 * After the last episode: a note over everything but Sleep, opaque, so nothing of the videos is left to
 * ask for. After [NOTE_MS] it goes black ([shown] says so to the caller, which then lets the screen go
 * off); a touch brings it back, and so does the screen coming on ([screenOns] counts that). It is the
 * lock too: the corner hold opens the PIN pad, and the right PIN goes to [unlockWithPin].
 */
@Composable
fun EpisodesOverOverlay(attempts: PinAttempts, unlockWithPin: suspend (String) -> Boolean, screenOns: Int, shown: (Boolean) -> Unit) {
    var touches by remember { mutableIntStateOf(0) }
    var note by remember { mutableIntStateOf(1) } // 1 while the note shows, 0 once it is black
    LaunchedEffect(touches, screenOns) {
        note = 1
        shown(true)
        delay(NOTE_MS)
        note = 0
        shown(false)
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        AnimatedVisibility(note == 1, enter = fadeIn(tween(FADE_MS)), exit = fadeOut(tween(FADE_MS))) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = LocalSideInset.current + 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(painterResource(R.drawable.ic_moon), contentDescription = null, tint = MOON, modifier = Modifier.size(96.dp))
                Text(stringResource(R.string.episodes_over), color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 46.sp)
                Text(stringResource(R.string.episodes_over_ask), color = SOFT, fontSize = 24.sp, textAlign = TextAlign.Center, lineHeight = 30.sp)
            }
        }
        LockOverlay(attempts, unlockWithPin, showsTouches = false, onTouch = { touches++ })
    }
}

/** How long the note stays before the screen goes black. */
internal const val NOTE_MS = 60_000L

private const val FADE_MS = 600
private val MOON = Color(0xFFFFC53D)
private val SOFT = Color(0xFFB9C0CC)
