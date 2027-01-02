package app.backseat.remote.videos

import app.backseat.protocol.FileEntry
import app.backseat.protocol.MARK_END_BYTES
import app.backseat.protocol.freeVideoName
import app.backseat.protocol.isSafeVideoPath
import app.backseat.protocol.isVideoMark
import app.backseat.protocol.secure.SystemCrypto
import app.backseat.protocol.videoMark
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileHandle
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.use
import kotlin.coroutines.CoroutineContext

/** One video on this phone. [folder] is its section, as on the player; [playable] is what this phone can do with it. */
data class PhoneVideo(
    val path: String,
    val folder: String,
    val name: String,
    val bytes: Long,
    val mark: String,
    val durationMs: Long,
    val playable: Boolean,
) {
    val title: String get() = name.substringBeforeLast('.').ifEmpty { name }
}

/** What the phone's own video library says about a file. */
data class VideoLook(val durationMs: Long, val playable: Boolean)

interface VideoProbe {
    suspend fun look(path: String): VideoLook

    /** A JPEG of the video, or null. */
    suspend fun thumb(path: String): ByteArray?
}

/**
 * The videos on this phone: everything in [root], its folders being the sections, whoever put it there. A
 * copy under way lives in [parts], under the video's mark, and moves into [root] only when it is whole, so
 * [root] never holds half a video. File work runs on [work]; every call is safe from any thread.
 */
class PhoneVideos(
    private val files: FileSystem,
    private val root: Path,
    private val parts: Path,
    private val probe: VideoProbe,
    private val work: CoroutineContext,
    /** Room left on the phone, in bytes. */
    private val free: () -> Long,
) {
    private val _videos = MutableStateFlow<List<PhoneVideo>?>(null)

    /** In the order to show them; null until [refresh] first ran. */
    val videos: StateFlow<List<PhoneVideo>?> = _videos.asStateFlow()

    private val lock = Mutex()

    private data class Seen(val bytes: Long, val changedMs: Long?, val video: PhoneVideo)

    /** By path: a file is read again only when its size or time changed. */
    private val seen = HashMap<String, Seen>()

    fun freeBytes(): Long = free()

    suspend fun refresh() = withContext(work) { lock.withLock { scan() } }

    /** [refresh], for showing: a folder that cannot be read now leaves the list as it was. */
    suspend fun tryRefresh() {
        try {
            refresh()
        } catch (_: IOException) {
        }
    }

    private suspend fun scan() {
        files.createDirectories(root)
        files.createDirectories(parts)
        val found = files.listRecursively(root).mapNotNull { path ->
            val folder = path.parent!!.relativeTo(root).toString().let { if (it == ".") "" else it }
            if (!isSafeVideoPath(folder, path.name)) return@mapNotNull null
            val meta = files.metadataOrNull(path)?.takeIf { it.isRegularFile } ?: return@mapNotNull null
            Triple(path, folder, meta)
        }.toList()
        val videos = found.mapNotNull { (path, folder, meta) ->
            currentCoroutineContext().ensureActive()
            val key = path.toString()
            val bytes = meta.size ?: 0
            seen[key]?.takeIf { it.bytes == bytes && it.changedMs == meta.lastModifiedAtMillis }?.let { return@mapNotNull it.video }
            val mark = try {
                markOf(path, bytes)
            } catch (e: IOException) {
                return@mapNotNull null // gone meanwhile
            }
            val look = probe.look(key)
            PhoneVideo(key, folder, path.name, bytes, mark, look.durationMs, look.playable)
                .also { seen[key] = Seen(bytes, meta.lastModifiedAtMillis, it) }
        }
        seen.keys.retainAll(videos.mapTo(HashSet()) { it.path })
        _videos.value = videos.sortedWith(compareBy<PhoneVideo, String>(NaturalOrder) { it.folder }.thenBy(NaturalOrder) { it.title })
    }

    private fun FileHandle.bytesAt(from: Long, max: Int = MARK_END_BYTES): ByteArray {
        val bytes = ByteArray(max)
        var got = 0
        while (got < bytes.size) {
            val n = read(from + got, bytes, got, bytes.size - got)
            if (n <= 0) break
            got += n
        }
        return bytes.copyOf(got)
    }

    suspend fun thumb(video: PhoneVideo): ByteArray? = probe.thumb(video.path)

    suspend fun delete(video: PhoneVideo) {
        withContext(work) {
            try {
                files.delete(video.path.toPath(), mustExist = false)
            } catch (_: IOException) {
                // Still there: the list goes on showing it.
            }
        }
        tryRefresh()
    }

    /**
     * Takes in the file at [from], a copy made for this app, as a video called [name]; [from] is gone
     * afterwards either way. False when it cannot be one, true also when the video is here already.
     */
    suspend fun take(from: String, name: String): Boolean = withContext(work) {
        val file = from.toPath()
        val safe = name.map { if (it == '/' || it == '\\' || it.code < 32) '-' else it }.joinToString("").trimStart('.')
        try {
            if (!isSafeVideoPath("", safe) || (files.metadata(file).size ?: 0) == 0L) return@withContext false
            val mark = markOf(file, files.metadata(file).size!!)
            lock.withLock {
                if (_videos.value == null) scan()
                if (_videos.value.orEmpty().any { it.mark == mark }) return@withLock
                files.createDirectories(root)
                files.atomicMove(file, root / freeName(root, safe))
                scan()
            }
            true
        } catch (_: IOException) {
            false
        } finally {
            files.delete(file, mustExist = false)
        }
    }

    private fun markOf(path: Path, bytes: Long): String =
        files.openReadOnly(path).use { videoMark(bytes, it.bytesAt(0), it.bytesAt(maxOf(0, bytes - MARK_END_BYTES))) }

    /** Reads [video] for the player: hands [use] a way to read up to so many bytes from a byte on, and one to work out its SHA-256. */
    suspend fun <R> read(video: PhoneVideo, use: suspend (sha256: suspend () -> String, read: suspend (Long, Int) -> ByteArray) -> R): R = withContext(work) {
        val path = video.path.toPath()
        files.openReadOnly(path).use { file -> use({ sumOf(path) }) { from, max -> file.bytesAt(from, max) } }
    }

    // --- Copies under way ---

    /** What there is of a copy of [mark], in bytes. */
    suspend fun copied(mark: String): Long = withContext(work) { files.metadataOrNull(partOf(mark))?.size ?: 0 }

    /** Goes on with the copy of [mark], calling [write] with what adds bytes at its end. */
    suspend fun append(mark: String, write: suspend (add: (ByteArray) -> Unit) -> Unit) = withContext(work) {
        files.createDirectories(parts)
        val sink = files.appendingSink(partOf(mark))
        val buffer = okio.Buffer()
        try {
            write { bytes ->
                buffer.write(bytes)
                sink.write(buffer, bytes.size.toLong())
            }
            sink.flush()
        } finally {
            sink.close()
        }
    }

    suspend fun discard(mark: String) = withContext(work) { files.delete(partOf(mark), mustExist = false) }

    /** Drops every copy begun of a video that is not in [marks]: gone from the player, or not wanted here. */
    suspend fun discardOthers(marks: Set<String>) = withContext(work) {
        files.listOrNull(parts).orEmpty().filter { it.name.removeSuffix(PART) !in marks }.forEach { files.delete(it, mustExist = false) }
    }

    /**
     * Takes the copy of [entry] in as a video if all of it agrees with [sha256]; otherwise throws it away
     * and returns false. A name already taken by another video gets a number.
     */
    suspend fun finish(entry: FileEntry, sha256: String): Boolean = withContext(work) {
        val part = partOf(entry.mark)
        if (sumOf(part) != sha256) {
            files.delete(part, mustExist = false)
            return@withContext false
        }
        check(isSafeVideoPath(entry.folder, entry.name))
        lock.withLock {
            val folder = entry.folder.split('/').filter { it.isNotEmpty() }.fold(root) { path, segment -> path / segment }
            files.createDirectories(folder)
            files.atomicMove(part, folder / freeName(folder, entry.name))
            scan()
        }
        true
    }

    private fun freeName(folder: Path, name: String): String = freeVideoName(name) { files.exists(folder / it) }

    private suspend fun sumOf(path: Path): String {
        val sum = SystemCrypto.sha256()
        files.openReadOnly(path).use {
            var at = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val bytes = it.bytesAt(at)
                if (bytes.isEmpty()) return sum.digest().toHexString()
                sum.add(bytes)
                at += bytes.size
            }
        }
    }

    private fun partOf(mark: String): Path {
        require(isVideoMark(mark)) { "not a mark" }
        return parts / (mark + PART)
    }

    private companion object {
        const val PART = ".part"
    }
}

/** Case-insensitive, with runs of digits compared as numbers, as the player orders its videos. */
private object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val byPart = if (a[i].isDigit() && b[j].isDigit()) {
                val x = a.substring(i).takeWhile { it.isDigit() }
                val y = b.substring(j).takeWhile { it.isDigit() }
                i += x.length
                j += y.length
                compareValuesBy(x.trimStart('0'), y.trimStart('0'), { it.length }, { it })
            } else {
                a[i++].lowercaseChar().compareTo(b[j++].lowercaseChar())
            }
            if (byPart != 0) return byPart
        }
        val byLength = (a.length - i) - (b.length - j)
        return if (byLength != 0) byLength else a.compareTo(b) // so two folders never mix
    }
}
