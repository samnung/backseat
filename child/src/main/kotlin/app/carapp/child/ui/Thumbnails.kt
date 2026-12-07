package app.carapp.child.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import android.util.Size
import androidx.core.graphics.scale
import androidx.core.net.toUri
import app.carapp.child.core.CarController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.ByteArrayOutputStream

/**
 * Video thumbnails as JPEG bytes, [WIDTH] px wide, cached in memory. Used by the library grid and
 * served to the remote, so it deals in bytes only.
 *
 * Three stages, each tried when the one before fails: the platform's thumbnail; a frame taken
 * with the platform's MediaMetadataRetriever; a frame taken with Media3, the stack that plays the
 * videos (the platform cannot read some files that play fine, e.g. H.264 stored as `avc3`).
 */
class Thumbnails(private val context: Context, private val controller: CarController) {

    // At most two thumbnails are made at a time, so a full grid does not swamp the IO pool.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))

    private val media3 = Media3Frames(context)

    private val loader = OnceLoader<String>(
        scope = scope,
        maxBytes = CACHE_BYTES,
        stages = listOf({ fromPlatform(it) }, { fromRetriever(it) }, { fromMedia3(it) }),
        onFallback = { key, stage, errors ->
            Log.i(TAG, "thumbnail for $key from ${STAGES[stage]} after: ${errors.joinToString()}")
        },
        onFailed = { key, errors -> Log.w(TAG, "no thumbnail for $key: ${errors.joinToString()}") },
    )

    /** The thumbnail of [videoId], or null if the video is unknown or no picture can be made. Main-safe. */
    suspend fun jpeg(videoId: String): ByteArray? {
        val uri = controller.uriOf(videoId) ?: return null
        // The uri is part of the key: a file replaced under the same name gets a new uri.
        return loader.get("$videoId|$uri", uri)
    }

    /** Stops loads in progress; for when the service ends. */
    fun close() = scope.cancel()

    private fun fromPlatform(uri: String): ByteArray? =
        encode(context.contentResolver.loadThumbnail(uri.toUri(), Size(WIDTH, WIDTH), null))

    /** A frame a little way into the video, taken by the platform. */
    private fun fromRetriever(uri: String): ByteArray? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri.toUri())
            val atMs = thumbnailFrameAtMs(retriever.durationMs())
            val frame = retriever.getScaledFrameAtTime(
                atMs * 1_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, WIDTH, WIDTH,
            ) ?: return null
            return encode(frame)
        } finally {
            retriever.release()
        }
    }

    /** A frame a little way into the video, taken by Media3. */
    private suspend fun fromMedia3(uri: String): ByteArray? =
        encode(media3.frame(uri, thumbnailFrameAtMs(durationOf(uri))))

    /** The duration from the file's metadata, which the platform reads even where it cannot decode; 0 if unknown. */
    private fun durationOf(uri: String): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri.toUri())
            retriever.durationMs()
        } catch (e: Exception) {
            0
        } finally {
            retriever.release()
        }
    }

    private fun MediaMetadataRetriever.durationMs(): Long =
        extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0

    /** Scales [bitmap] to [WIDTH] px wide and encodes it as JPEG; recycles it. Null if encoding fails. */
    private fun encode(bitmap: Bitmap): ByteArray? {
        val scaled = if (bitmap.width == WIDTH || bitmap.width <= 0) bitmap else {
            val height = (bitmap.height.toLong() * WIDTH / bitmap.width).toInt().coerceAtLeast(1)
            bitmap.scale(WIDTH, height)
        }
        return try {
            ByteArrayOutputStream().use { out ->
                if (scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) out.toByteArray() else null
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "CarApp"
        const val WIDTH = 320
        const val QUALITY = 80
        const val CACHE_BYTES = 8 * 1024 * 1024
        val STAGES = listOf("platform thumbnail", "MediaMetadataRetriever frame", "Media3 frame")
    }
}
