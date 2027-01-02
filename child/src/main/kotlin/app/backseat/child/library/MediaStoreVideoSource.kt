package app.backseat.child.library

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

class MediaStoreVideoSource(private val context: Context) : VideoSource {

    override suspend fun scan(): List<VideoFile> = withContext(Dispatchers.IO) {
        try {
            query()
        } catch (e: RuntimeException) { // no permission, or whatever the media database throws
            throw IOException("cannot read the videos", e)
        }
    }

    private fun query(): List<VideoFile> {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
        )
        val cursor = context.contentResolver.query(collection, projection, null, null, null)
            ?: throw IOException("the media database does not answer")
        val files = mutableListOf<VideoFile>()
        cursor.use {
            val idCol = it.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val pathCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
            val durationCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val changedCol = it.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            while (it.moveToNext()) {
                val relativePath = it.getString(pathCol) ?: continue
                if (!relativePath.startsWith("Movies/")) continue
                val displayName = it.getString(nameCol) ?: continue
                val durationMs = if (it.isNull(durationCol)) 0L else it.getLong(durationCol)
                files += VideoFile(
                    id = LibraryBuilder.videoId(relativePath, displayName),
                    uri = ContentUris.withAppendedId(collection, it.getLong(idCol)).toString(),
                    relativePath = relativePath,
                    displayName = displayName,
                    durationMs = durationMs,
                    playable = durationMs > 0,
                    bytes = if (it.isNull(sizeCol)) 0L else it.getLong(sizeCol),
                    changedS = if (it.isNull(changedCol)) 0L else it.getLong(changedCol),
                )
            }
        }
        return files
    }
}
