package app.backseat.child.library

import app.backseat.protocol.FileEntry
import java.io.Closeable

/** The videos as files, for a remote that copies them (`/v3/files`). Reads only. */
interface VideoFiles {
    /** Every video under `Movies`, whether or not this phone can play it. */
    suspend fun entries(): List<FileEntry>

    /** The file of video [id], or null when there is none or it cannot be read. */
    suspend fun open(id: String): OpenVideo?
}

/** One file open for reading. Its calls block, and throw [java.io.IOException] when the file goes away. */
interface OpenVideo : Closeable {
    /** Up to [max] bytes from byte [from]; fewer only at the end of the file, none past it. */
    fun read(from: Long, max: Int): ByteArray
}

object NoVideoFiles : VideoFiles {
    override suspend fun entries(): List<FileEntry> = emptyList()
    override suspend fun open(id: String): OpenVideo? = null
}
