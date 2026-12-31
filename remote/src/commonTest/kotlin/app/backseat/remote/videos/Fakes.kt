package app.backseat.remote.videos

import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.FILE_PUT_BYTES
import app.backseat.protocol.FileEntry
import app.backseat.protocol.MARK_END_BYTES
import app.backseat.protocol.secure.SystemCrypto
import app.backseat.protocol.videoMark
import app.backseat.remote.net.FileLink
import app.backseat.remote.net.FileLinkException
import app.backseat.remote.net.Sent
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.yield
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.coroutines.CoroutineContext

fun film(seed: Int, size: Int = 300_000) = ByteArray(size) { (it * 7 + seed).toByte() }

fun markOf(bytes: ByteArray) =
    videoMark(bytes.size.toLong(), bytes.copyOf(minOf(bytes.size, MARK_END_BYTES)), bytes.copyOfRange(maxOf(0, bytes.size - MARK_END_BYTES), bytes.size))

/** The player's side: files by id, their folder and name in front. */
class FakePlayerFiles(vararg videos: Triple<String, String, ByteArray>) {
    val videos = videos.toMutableList()

    /** Pieces handed out before the link breaks; null: it holds. */
    var breaksAfter: Int? = null

    /** Pieces handed out before nothing more comes. */
    var hangsAfter: Int? = null

    /** Ids whose bytes arrive changed this many times. */
    var spoiled = mutableMapOf<String, Int>()
    val asked = mutableListOf<Pair<String, Long>>()

    /** Videos sent here, each with how much of it was here already. */
    val sent = mutableListOf<Pair<String, Long>>()
    val halves = mutableMapOf<String, ByteArray>()
    var room = Long.MAX_VALUE

    /** So many videos arrive changed. */
    var spoilsSent = 0
    var open = 0
    var lists = 0

    private fun id(video: Triple<String, String, ByteArray>) = "${video.first}|${video.second}"

    fun link() = object : FileLink {
        init {
            open++
        }

        override suspend fun list(): List<FileEntry> {
            lists++
            return videos.map { FileEntry(id(it), markOf(it.third), it.first, it.second, it.third.size.toLong()) }
        }

        override fun pieces(id: String, from: Long): Flow<ByteArray> = flow {
            asked += id to from
            val bytes = videos.first { id(it) == id }.third.copyOf()
            val spoil = (spoiled[id] ?: 0) > 0
            if (spoil) spoiled[id] = spoiled.getValue(id) - 1
            var given = 0
            for (at in from.toInt() until bytes.size step FILE_PIECE_BYTES) {
                if (breaksAfter == given) throw FileLinkException("broken")
                if (hangsAfter == given) awaitCancellation()
                val piece = bytes.copyOfRange(at, minOf(bytes.size, at + FILE_PIECE_BYTES))
                if (spoil) piece[0]++
                emit(piece)
                given++
            }
        }

        override suspend fun sum(id: String) = SystemCrypto.sha256(videos.first { id(it) == id }.third).toHexString()

        override suspend fun send(video: FileEntry, sha256: suspend () -> String, read: suspend (Long, Int) -> ByteArray, onSent: (Long) -> Unit): Sent {
            sent += "${video.folder}|${video.name}" to (halves[video.mark]?.size?.toLong() ?: 0)
            if (!video.name.endsWith(".mp4")) return Sent.Refused
            if (video.bytes > room) return Sent.Full(video.bytes - room)
            var have = halves[video.mark] ?: ByteArray(0)
            var given = 0
            while (have.size < video.bytes) {
                if (breaksAfter == given) throw FileLinkException("broken")
                have += read(have.size.toLong(), FILE_PUT_BYTES)
                halves[video.mark] = have
                onSent(have.size.toLong())
                yield() // as on a real connection, others get to run meanwhile
                given++
            }
            halves -= video.mark
            if (spoilsSent > 0) {
                spoilsSent--
                return Sent.Wrong
            }
            check(SystemCrypto.sha256(have).toHexString() == sha256())
            videos += Triple(video.folder, video.name, have)
            return Sent.Kept
        }

        override fun close() {
            open--
        }
    }
}

class FakeProbe : VideoProbe {
    var looks = 0
    override suspend fun look(path: String): VideoLook {
        looks++
        return VideoLook(60_000, playable = !path.endsWith(".mkv"))
    }

    override suspend fun thumb(path: String): ByteArray? = null
}

class MemoryChoice(override var wanted: Boolean? = null, override var skipped: Set<String> = emptySet()) : SyncChoice

class PhoneFixture(work: CoroutineContext, val fs: FakeFileSystem = FakeFileSystem()) {
    val root = "/docs/Movies".toPath()
    val parts = "/support/parts".toPath()
    val probe = FakeProbe()
    var free = 100_000_000_000L
    val phone = PhoneVideos(fs, root, parts, probe, work, free = { free })

    fun put(path: String, bytes: ByteArray) {
        val to = root / path
        fs.createDirectories(to.parent!!)
        fs.write(to) { write(bytes) }
    }

    fun read(path: String): ByteArray = fs.read(root / path) { readByteArray() }
    fun paths() = fs.listRecursively(root).filter { fs.metadata(it).isRegularFile }.map { it.relativeTo(root).toString() }.toSet()
    fun partsLeft() = fs.listOrNull(parts).orEmpty().size
}
