package app.backseat.child.ui

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.core.graphics.scale
import androidx.core.net.toUri
import app.backseat.child.core.CarController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Video thumbnails as JPEG bytes, [WIDTH] px wide. Used by the library grid and served to the
 * remote, so it deals in bytes only.
 *
 * A finished thumbnail is kept in memory and on disk (under the app's cache dir), so each video is
 * decoded once. Otherwise three stages, each tried when the one before fails: the platform's
 * thumbnail; a frame taken with the platform's MediaMetadataRetriever; a frame taken with Media3,
 * the stack that plays the videos (the platform cannot read some files that play fine, e.g. H.264
 * stored as `avc3`). "No thumbnail" is remembered for the session only, so it is tried again on the
 * next start.
 */
class Thumbnails(private val context: Context, private val controller: CarController) {

    /** A video to make a thumbnail of. */
    private data class Video(val id: String, val uri: String) {
        // The uri is part of the key: a file replaced under the same name gets a new uri.
        val key: String get() = "$id|$uri"
    }

    // At most two thumbnails are made at a time, so a full grid does not swamp the IO pool.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))

    private val media3 = Media3Frames(context)

    private val dir = File(context.cacheDir, "thumbnails")

    /** The disk file worked out for a load in progress, so the result can be written there. */
    private val diskFiles = ConcurrentHashMap<String, File>()

    private val loader = OnceLoader<Video>(
        scope = scope,
        maxBytes = CACHE_BYTES,
        stages = listOf({ fromDisk(it) }, { fromPlatform(it.uri) }, { fromRetriever(it.uri) }, { fromMedia3(it.uri) }),
        onLoaded = { key, stage, errors, bytes ->
            if (stage == 0) Log.d(TAG, "thumbnail for $key from disk") else writeToDisk(key, bytes)
            if (errors.isNotEmpty()) Log.i(TAG, "thumbnail for $key from ${STAGES[stage]} after: ${errors.joinToString()}")
            diskFiles.remove(key)
        },
        onFailed = { key, errors ->
            diskFiles.remove(key)
            Log.w(TAG, "no thumbnail for $key: ${errors.joinToString()}")
        },
    )

    init {
        // After each scan that changed the library, drop pictures of videos that are gone.
        scope.launch {
            controller.state.map { it.libraryRevision }.distinctUntilChanged().filter { it > 0 }.collect { prune() }
        }
    }

    /** The thumbnail of [videoId], or null if the video is unknown or no picture can be made. Main-safe. */
    suspend fun jpeg(videoId: String): ByteArray? {
        val uri = controller.uriOf(videoId) ?: return null
        val video = Video(videoId, uri)
        return loader.get(video.key, video)
    }

    /** Stops loads in progress; for when the service ends. */
    fun close() = scope.cancel()

    // --- Disk ---

    /** The cached picture, if there is a sound one; a damaged or empty file is deleted. */
    private fun fromDisk(video: Video): ByteArray? {
        val file = diskFileOf(video) ?: return null
        diskFiles[video.key] = file
        if (!file.exists()) return null
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            null
        }
        if (bytes == null || !isPicture(bytes)) {
            Log.w(TAG, "dropping damaged cached thumbnail ${file.name}")
            file.delete()
            return null
        }
        return bytes
    }

    /** Written to a temporary file and renamed, so a reader never sees half a picture. */
    private fun writeToDisk(key: String, bytes: ByteArray) {
        val file = diskFiles[key] ?: return
        try {
            dir.mkdirs()
            val temp = File(dir, "${file.name}.${System.nanoTime()}.tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                temp.delete()
                return
            }
            dir.list()?.let { names -> ThumbnailFiles.olderVersions(names.toList(), file.name).forEach { File(dir, it).delete() } }
        } catch (e: Exception) {
            Log.w(TAG, "cannot keep thumbnail ${file.name}: $e")
        }
    }

    private fun prune() {
        val names = dir.list()?.toList() ?: return
        val ids = controller.library().sections.flatMapTo(HashSet()) { section -> section.videos.map { it.id } }
        ThumbnailFiles.toPrune(names, ids).forEach { File(dir, it).delete() }
    }

    /** The disk file for [video], named after its id, size and modified time; null if those cannot be read. */
    private fun diskFileOf(video: Video): File? {
        val uri = video.uri.toUri()
        val (size, modifiedSeconds) = when (uri.scheme) {
            ContentResolver.SCHEME_FILE -> {
                val file = File(uri.path ?: return null)
                if (!file.exists()) return null
                file.length() to file.lastModified() / 1000
            }
            else -> try {
                context.contentResolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED), null, null, null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst() || cursor.isNull(0)) return null
                    cursor.getLong(0) to cursor.getLong(1)
                } ?: return null
            } catch (e: Exception) {
                return null
            }
        }
        return File(dir, ThumbnailFiles.name(video.id, size, modifiedSeconds))
    }

    private fun isPicture(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return bounds.outWidth > 0 && bounds.outHeight > 0
    }

    // --- Stages ---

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
        encode(media3.frame(uri, thumbnailFrameAtMs(durationOf(uri))), recycle = false) // Media3 may still hold it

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

    /** Scales [bitmap] to [WIDTH] px wide and encodes it as JPEG; recycles it if [recycle]. Null if encoding fails. */
    private fun encode(bitmap: Bitmap, recycle: Boolean = true): ByteArray? {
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
            if (recycle) bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "Backseat"
        const val WIDTH = 320
        const val QUALITY = 80
        const val CACHE_BYTES = 8 * 1024 * 1024
        val STAGES = listOf("disk cache", "platform thumbnail", "MediaMetadataRetriever frame", "Media3 frame")
    }
}
