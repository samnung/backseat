package app.backseat.remote.videos

import okio.FileHandle
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.use

/*
 * An MP4 file names the way its pictures are packed with four letters. For H.264 and H.265 there are two
 * names each, which differ only in where the decoder may find its settings: in the file's description alone, or
 * among the pictures too. Apple's player refuses the latter, `avc3` and `hev1`, whole, even when the settings are in
 * the description as well, and then it plays the very same file once the name is changed.
 */

private val names = mapOf("avc3" to "avc1", "hev1" to "hvc1")

/** Whether the file at [path] is one that [relabelForApple] helps. */
internal fun refusedByApple(files: FileSystem, path: Path): Boolean = try {
    files.openReadOnly(path).use { it.labels().isNotEmpty() }
} catch (_: IOException) {
    false
}

/** Changes the names in the file at [path] itself, so this is for a copy: the video would no longer be the same to the player. */
internal fun relabelForApple(files: FileSystem, path: Path) = files.openReadWrite(path, mustExist = true).use { file ->
    for ((at, name) in file.labels()) file.write(at, name.encodeToByteArray(), 0, 4)
}

private class Box(val name: String, val at: Long, val body: Long, val end: Long)

/** Where there is a name to change, and what to. */
private fun FileHandle.labels(): List<Pair<Long, String>> {
    val tracks = boxes(0, size()).filter { it.name == "moov" }.flatMap { inside(it) }.filter { it.name == "trak" }
    val descriptions = listOf("mdia", "minf", "stbl", "stsd").fold(tracks) { found, name -> found.flatMap { inside(it) }.filter { it.name == name } }
    return descriptions.flatMap { boxes(it.body + 8, it.end) } // a version and a count come first
        .filter { it.name in names && hasSettings(it) }
        .map { it.at + 4 to names.getValue(it.name) }
}

private fun FileHandle.inside(box: Box) = boxes(box.body, box.end)

private fun FileHandle.hasSettings(pictures: Box): Boolean = boxes(pictures.body + PICTURES_BYTES, pictures.end).any {
    when (it.name) {
        "avcC" -> it.body + 5 < it.end && byteAt(it.body + 5) and 0x1F > 0
        "hvcC" -> it.body + 22 < it.end && byteAt(it.body + 22) > 0
        else -> false
    }
}

/** The boxes from [from] to [end], as far as they make sense. */
private fun FileHandle.boxes(from: Long, end: Long): List<Box> {
    val found = mutableListOf<Box>()
    var at = from
    while (at + 8 <= end && found.size < MOST) {
        val head = bytes(at, 8) ?: break
        var body = at + 8
        val size = when (val short = head.number(0)) {
            0L -> end - at // up to the end
            1L -> {
                body += 8
                val long = bytes(at + 8, 8) ?: break
                if (long.number(0) > Int.MAX_VALUE) break
                (long.number(0) shl 32) or long.number(4)
            }
            else -> short
        }
        if (size < body - at || size > end - at) break
        found += Box(head.decodeToString(4, 8), at, body, at + size)
        at += size
    }
    return found
}

private fun ByteArray.number(from: Int): Long = (from until from + 4).fold(0L) { all, i -> (all shl 8) or (this[i].toLong() and 0xFF) }

private fun FileHandle.byteAt(at: Long): Int = bytes(at, 1)?.let { it[0].toInt() and 0xFF } ?: 0

private fun FileHandle.bytes(at: Long, count: Int): ByteArray? {
    val bytes = ByteArray(count)
    var got = 0
    while (got < count) {
        val more = read(at + got, bytes, got, count - got)
        if (more <= 0) return null
        got += more
    }
    return bytes
}

/** The fields before the boxes in what describes pictures. */
private const val PICTURES_BYTES = 78

/** More boxes side by side than any real file has; a broken one must not take for ever. */
private const val MOST = 10_000
