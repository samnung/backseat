package app.backseat.remote.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import app.backseat.remote.resources.Res
import app.backseat.remote.resources.camera
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource

/**
 * The camera picture: the newest [frame] that decodes, fitted into the space (never cropped or
 * stretched) and centred on black. Until a first frame has decoded, [placeholder] shows instead.
 *
 * Frames are decoded off the main thread, one at a time; frames that arrive meanwhile are dropped except
 * the newest, so nothing queues. A frame that does not decode is skipped and the last good picture stays
 * (the view model clears the frame, and so this view, when frames stop coming).
 */
@Composable
fun CameraView(frame: ByteArray, modifier: Modifier = Modifier, placeholder: @Composable () -> Unit = {}) =
    CameraView(frame, modifier, placeholder, decode = ::decodeFrame)

/** [decode] runs on a background thread; tests replace it. */
@Composable
internal fun CameraView(
    frame: ByteArray,
    modifier: Modifier = Modifier,
    placeholder: @Composable () -> Unit = {},
    decode: (ByteArray) -> ImageBitmap?,
) {
    val newest by rememberUpdatedState(frame)
    val decoder by rememberUpdatedState(decode)
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(Unit) {
        snapshotFlow { newest }
            .conflate()
            .collect { bytes ->
                val decoded = try {
                    withContext(Dispatchers.Default) { decoder(bytes) }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                if (decoded != null) picture = decoded
            }
    }
    val shown = picture
    if (shown == null) {
        placeholder()
    } else {
        Box(modifier.fillMaxSize().background(Color.Black).testTag("camera_view"), contentAlignment = Alignment.Center) {
            Image(shown, contentDescription = stringResource(Res.string.camera), modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

/** `null` for bytes that are not a picture. */
internal fun decodeFrame(bytes: ByteArray): ImageBitmap? = try {
    bytes.decodeToImageBitmap()
} catch (e: Exception) {
    null
}
