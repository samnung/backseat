package app.backseat.child.library

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.backseat.protocol.FileEntry
import app.backseat.protocol.MARK_END_BYTES
import app.backseat.protocol.videoMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/** The files behind [source]'s videos. A mark is worked out again only when the file's size or time changes. */
class MediaStoreVideoFiles(private val context: Context, private val source: VideoSource) : VideoFiles {

    private data class Marked(val bytes: Long, val changedS: Long, val mark: String)

    private val marks = ConcurrentHashMap<String, Marked>()

    override suspend fun entries(): List<FileEntry> = withContext(Dispatchers.IO) {
        val files = source.scan().filter { it.bytes > 0 }
        marks.keys.retainAll(files.mapTo(HashSet()) { it.id })
        files.mapNotNull { file ->
            currentCoroutineContext().ensureActive()
            val mark = markOf(file) ?: return@mapNotNull null
            FileEntry(file.id, mark, LibraryBuilder.sectionOf(file.relativePath), file.displayName, file.bytes)
        }
    }

    override suspend fun open(id: String): OpenVideo? = withContext(Dispatchers.IO) {
        source.scan().find { it.id == id }?.let(::open)
    }

    private fun markOf(file: VideoFile): String? {
        marks[file.id]?.takeIf { it.bytes == file.bytes && it.changedS == file.changedS }?.let { return it.mark }
        val mark = try {
            open(file)?.use {
                val head = it.read(0, MARK_END_BYTES)
                val tail = it.read(maxOf(0, file.bytes - MARK_END_BYTES), MARK_END_BYTES)
                videoMark(file.bytes, head, tail)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // gone since the scan, or unreadable: left out this time
        } ?: return null
        marks[file.id] = Marked(file.bytes, file.changedS, mark)
        return mark
    }

    private fun open(file: VideoFile): OpenVideo? = try {
        context.contentResolver.openFileDescriptor(Uri.parse(file.uri), "r")?.let(::Descriptor)
    } catch (e: Exception) {
        null
    }

    private class Descriptor(private val descriptor: ParcelFileDescriptor) : OpenVideo {
        private val channel = FileInputStream(descriptor.fileDescriptor).channel

        override fun read(from: Long, max: Int): ByteArray {
            val buffer = ByteBuffer.allocate(max)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, from + buffer.position()) <= 0) break
            }
            return if (buffer.hasRemaining()) buffer.array().copyOf(buffer.position()) else buffer.array()
        }

        override fun close() {
            channel.close()
            descriptor.close()
        }
    }
}
