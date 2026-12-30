package app.backseat.remote.ui

import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.LibrarySection
import app.backseat.protocol.PlayerState
import app.backseat.protocol.VideoItem
import app.backseat.remote.ConnectionStatus
import app.backseat.remote.RemoteUiState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlin.math.abs
import org.jetbrains.skia.EncodedImageFormat
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Surface

fun playing(
    title: String? = "Farm animals 03",
    videoId: String? = "v1",
    playing: Boolean = false,
    locked: Boolean = false,
    sleeping: Boolean = false,
    cameraOn: Boolean = false,
    volume: Int = 7,
    volumeMax: Int = 15,
    brightness: Int = 6,
    positionMs: Long = 65_000,
    durationMs: Long = 760_000,
    batteryPercent: Int? = null,
    charging: Boolean = false,
) = PlayerState(
    videoId = videoId, title = title, playing = playing, locked = locked, sleeping = sleeping,
    cameraOn = cameraOn, volume = volume, volumeMax = volumeMax, brightness = brightness,
    positionMs = positionMs, durationMs = durationMs, batteryPercent = batteryPercent, charging = charging,
)

fun connected(player: PlayerState = playing(), library: LibraryResponse? = null) =
    RemoteUiState(ConnectionStatus.Connected, player, library)

fun video(id: String, title: String = "Video $id", section: String = "Animals", positionMs: Long = 0, playable: Boolean = true) =
    VideoItem(id, title, section, durationMs = 300_000, positionMs = positionMs, playable = playable)

fun library(vararg sections: Pair<String, List<VideoItem>>) =
    LibraryResponse(1, null, sections.map { LibrarySection(it.first, it.second) })

/** A small valid PNG, decodable by Skia. */
fun pngBytes(): ByteArray {
    val surface = Surface.makeRasterN32Premul(8, 8)
    surface.canvas.clear(0xFFFF0000.toInt())
    return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
}

/** A JPEG of one colour, as the Android sends them (640x480 by default). */
fun jpegBytes(width: Int = 640, height: Int = 480, argb: Int = 0xFFFF0000.toInt()): ByteArray {
    val surface = Surface.makeRasterN32Premul(width, height)
    surface.canvas.clear(argb)
    return surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG)!!.bytes
}

enum class Px { Black, Red, Blue, Other }

/** The colour class of the pixel at fractions ([fx], [fy]) of the image. */
fun ImageBitmap.at(fx: Float, fy: Float): Px {
    val c = toPixelMap()[(width * fx).toInt().coerceIn(0, width - 1), (height * fy).toInt().coerceIn(0, height - 1)]
    return when {
        c.red < 0.1f && c.green < 0.1f && c.blue < 0.1f -> Px.Black
        c.red > 0.8f && c.green < 0.25f && c.blue < 0.25f -> Px.Red
        c.blue > 0.8f && c.red < 0.25f && c.green < 0.25f -> Px.Blue
        else -> Px.Other
    }
}

/**
 * Pixels of [color] (each channel within [tolerance]), in the middle half of the width and the middle 40 % of
 * the height when [middleOnly].
 */
fun ImageBitmap.count(color: Color, tolerance: Float = 0.03f, middleOnly: Boolean = false): Int {
    val pixels = toPixelMap()
    val xs = if (middleOnly) (width / 4) until (width * 3 / 4) else 0 until width
    val ys = if (middleOnly) (height * 3 / 10) until (height * 7 / 10) else 0 until height
    var n = 0
    for (x in xs) for (y in ys) {
        val p = pixels[x, y]
        if (abs(p.red - color.red) <= tolerance && abs(p.green - color.green) <= tolerance && abs(p.blue - color.blue) <= tolerance) n++
    }
    return n
}

/** At least one pixel of [color]. */
fun ImageBitmap.has(color: Color): Boolean = count(color) > 0

val ALL_MAIN_TAGS = listOf(
    "top_area", "progress", "btn_back10", "btn_playpause", "btn_fwd10", "btn_vol_down", "btn_vol_up",
    "btn_bright_down", "btn_bright_up", "btn_prev", "btn_next", "btn_lock", "btn_sleep", "btn_videos",
)

class FakeVideoPlayer : VideoPlayer {
    /** Path and starting position. */
    val opened = mutableListOf<Pair<String, Long>>()
    var closed = 0
    override val playing = MutableStateFlow(false)
    override var positionMs = 0L
    private var onEnd = {}

    override fun open(path: String, fromMs: Long, onEnd: () -> Unit) {
        opened += path to fromMs
        positionMs = fromMs
        this.onEnd = onEnd
        playing.value = true
    }
    override fun play() { playing.value = true }
    override fun pause() { playing.value = false }
    override fun close() { closed++; playing.value = false }
    fun ends() { playing.value = false; onEnd() }

    @Composable override fun Picture(modifier: Modifier) = Box(modifier)
}
