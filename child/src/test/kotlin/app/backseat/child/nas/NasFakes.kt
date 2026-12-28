package app.backseat.child.nas

import app.backseat.child.library.IncomingVideo
import app.backseat.child.library.OpenVideo
import app.backseat.child.library.VideoFiles
import app.backseat.child.library.VideoInbox
import app.backseat.protocol.FileEntry
import app.backseat.protocol.MARK_END_BYTES
import app.backseat.protocol.NasProblem
import app.backseat.protocol.videoMark
import java.io.IOException

fun film(size: Int, seed: Int = 0) = ByteArray(size) { (it * 13 + it / 256 + seed).toByte() }

fun ByteArray.piece(from: Long, max: Int) = if (from >= size) ByteArray(0) else copyOfRange(from.toInt(), minOf(size.toLong(), from + max).toInt())

fun markOf(bytes: ByteArray) = videoMark(bytes.size.toLong(), bytes.piece(0, MARK_END_BYTES), bytes.piece(maxOf(0L, bytes.size.toLong() - MARK_END_BYTES), MARK_END_BYTES))

class FakeNas : Nas {
    val files = sortedMapOf<String, ByteArray>()
    val changed = mutableMapOf<String, Long>()
    var password = "right"
    var id = "nas-1"
    var problem: NasProblem? = null
    var connects = 0
    var open = 0
    /** Pieces read from here on fail once. */
    var breaksAfter = Int.MAX_VALUE
    var reads = 0
    var onRead: (String) -> Unit = {}
    var onList: (String) -> Unit = {}
    /** The ids by address; null: everywhere [id]. */
    var at: Map<String, String>? = null
    val signedInAt = mutableListOf<String>()

    override fun connect(account: NasAccount, expected: String?): NasSession {
        connects++
        problem?.let { throw NasException(it) }
        val id = at.let { if (it == null) id else it[account.address] ?: throw NasException(NasProblem.NotFound) }
        if (expected != null && expected != id) throw NasException(NasProblem.Another)
        signedInAt += account.address
        if (account.password != password) throw NasException(NasProblem.Refused)
        open++
        return object : NasSession {
            override val serverId = id
            override fun list(path: String): List<NasEntry> {
                onList(path)
                val prefix = if (path.isEmpty()) "" else "$path/"
                val inside = files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
                if (inside.isEmpty() && path.isNotEmpty()) throw NasException(NasProblem.NoFolder)
                return inside.map { it.substringBefore('/') to ('/' in it) }.distinct().map { (name, folder) ->
                    if (folder) NasEntry(name, true) else entry("$prefix$name")!!
                }
            }
            override fun entry(path: String) = files[path]?.let { NasEntry(path.substringAfterLast('/'), false, it.size.toLong(), changed[path] ?: 1) }
            override fun open(path: String): OpenVideo {
                val bytes = files[path] ?: throw NasException(NasProblem.NoFolder)
                return object : OpenVideo {
                    override fun read(from: Long, max: Int): ByteArray {
                        onRead(path)
                        if (++reads > breaksAfter) { breaksAfter = Int.MAX_VALUE; throw IOException("broken") }
                        return bytes.piece(from, max)
                    }
                    override fun close() {}
                }
            }
            override fun close() { open-- }
        }
    }
}

class FakeNasStore(override var memory: NasMemory? = null) : NasStore

/** The player's `Movies`, by `folder/name`, and what is on its way there. */
class FakeMovies : VideoFiles, VideoInbox {
    val videos = linkedMapOf<String, ByteArray>()
    val halves = mutableMapOf<String, ByteArray>()
    var free = 100_000_000_000L
    var added = 0L
    var spoils = false

    override suspend fun entries() = videos.map { (path, bytes) ->
        FileEntry(path, markOf(bytes), path.substringBeforeLast('/', ""), path.substringAfterLast('/'), bytes.size.toLong())
    }
    override suspend fun open(id: String): OpenVideo? = null
    override fun freeBytes() = free

    override suspend fun open(mark: String, folder: String, name: String): IncomingVideo = object : IncomingVideo {
        override val have get() = (halves[mark]?.size ?: 0).toLong()
        override fun add(bytes: ByteArray) {
            halves[mark] = (halves[mark] ?: ByteArray(0)) + (if (spoils) ByteArray(bytes.size) else bytes)
            added += bytes.size
        }
        override fun read(from: Long, max: Int) = halves[mark]!!.piece(from, max)
        override fun keep() { videos["$folder/$name"] = halves.remove(mark)!! }
        override fun discard() { halves.remove(mark) }
        override fun close() {}
    }
}
