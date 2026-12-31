package app.backseat.child.library

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import app.backseat.protocol.freeVideoName
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Puts videos into `Movies` through the media store, which needs no permission for an app's own files. On
 * its way in a video is a pending entry: other apps, and the player's own library, do not see it, it
 * survives a restart under the name of its mark, and Android clears away one nobody finished in a week.
 */
class MediaStoreVideoInbox(context: Context) : VideoInbox {
    private val resolver: ContentResolver = context.contentResolver

    override fun freeBytes(): Long = StatFs(Environment.getExternalStorageDirectory().path).availableBytes

    override suspend fun open(mark: String, folder: String, name: String): IncomingVideo? {
        val extension = name.substringAfterLast('.', "").lowercase()
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.takeIf { it.startsWith("video/") } ?: return null
        val pendingName = "$mark.$extension"
        val uri = try {
            pending(pendingName) ?: resolver.insert(VIDEOS, ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, pendingName)
                put(MediaStore.Video.Media.MIME_TYPE, type)
                put(MediaStore.Video.Media.RELATIVE_PATH, pathOf(folder))
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }) ?: throw IOException("the media store took no entry")
        } catch (e: RuntimeException) {
            throw IOException("the media store refused", e)
        }
        return Entry(uri, folder, name, resolver.openFileDescriptor(uri, "rw") ?: throw IOException("no file behind the entry"))
    }

    private fun pathOf(folder: String) = if (folder.isEmpty()) "Movies/" else "Movies/$folder/"

    private fun pending(pendingName: String): Uri? {
        val which = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Video.Media.DISPLAY_NAME} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(pendingName))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
        }
        return resolver.query(VIDEOS, arrayOf(MediaStore.Video.Media._ID), which, null)?.use {
            if (it.moveToFirst()) ContentUris.withAppendedId(VIDEOS, it.getLong(0)) else null
        }
    }

    private fun taken(folder: String, name: String): Boolean = resolver.query(
        VIDEOS, arrayOf(MediaStore.Video.Media._ID),
        "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.DISPLAY_NAME} = ?", arrayOf(pathOf(folder), name), null,
    )?.use { it.count > 0 } ?: false

    private inner class Entry(
        private val uri: Uri,
        private val folder: String,
        private val name: String,
        private val descriptor: ParcelFileDescriptor,
    ) : IncomingVideo {
        private val input = FileInputStream(descriptor.fileDescriptor).channel
        private val output = FileOutputStream(descriptor.fileDescriptor).channel

        override var have = input.size()
            private set

        override fun add(bytes: ByteArray) {
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) have += output.write(buffer, have)
        }

        override fun read(from: Long, max: Int): ByteArray {
            val buffer = ByteBuffer.allocate(max)
            while (buffer.hasRemaining()) {
                if (input.read(buffer, from + buffer.position()) <= 0) break
            }
            return buffer.array().copyOf(buffer.position())
        }

        override fun keep() {
            output.force(true)
            try {
                // One update for both: the entry is never seen under the name of its mark.
                val updated = resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, freeVideoName(name) { taken(folder, it) })
                    put(MediaStore.Video.Media.RELATIVE_PATH, pathOf(folder)) // the remote may have moved it since it was begun
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null)
                if (updated != 1) throw IOException("the entry is gone")
            } catch (e: RuntimeException) {
                throw IOException("the media store refused", e)
            }
        }

        override fun discard() {
            resolver.delete(uri, null, null)
        }

        override fun close() {
            input.close()
            output.close()
            descriptor.close()
        }
    }

    private companion object {
        val VIDEOS: Uri = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
}
