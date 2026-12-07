package app.carapp.child.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.util.LruCache
import android.util.Size
import app.carapp.child.core.CarController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Video thumbnails as JPEG bytes, [WIDTH] px wide, cached in memory. Used by the library grid and,
 * later, served to the remote, so it deals in bytes only.
 */
class Thumbnails(private val context: Context, private val controller: CarController) {

    private val cache = object : LruCache<String, ByteArray>(CACHE_BYTES) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    // At most two thumbnails are made at a time, so a full grid does not swamp the IO pool.
    private val worker = Dispatchers.IO.limitedParallelism(2)

    /** The thumbnail of [videoId], or null if the video is unknown or no picture can be made. Main-safe. */
    suspend fun jpeg(videoId: String): ByteArray? {
        val uri = controller.uriOf(videoId) ?: return null
        val key = "$videoId|$uri"
        cache.get(key)?.let { return it }
        return withContext(worker) {
            cache.get(key) ?: make(uri)?.also { cache.put(key, it) }
        }
    }

    private fun make(uri: String): ByteArray? {
        val bitmap = try {
            context.contentResolver.loadThumbnail(Uri.parse(uri), Size(WIDTH, WIDTH), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Expected for a broken file; anything else is worth seeing in the log.
            Log.w("CarApp", "no thumbnail for $uri: $e")
            return null
        }
        val scaled = if (bitmap.width == WIDTH || bitmap.width <= 0) bitmap else {
            val height = (bitmap.height.toLong() * WIDTH / bitmap.width).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, WIDTH, height, true)
        }
        return try {
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
                out.toByteArray()
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    private companion object {
        const val WIDTH = 320
        const val QUALITY = 80
        const val CACHE_BYTES = 8 * 1024 * 1024
    }
}
