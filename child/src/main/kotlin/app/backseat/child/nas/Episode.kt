package app.backseat.child.nas

import app.backseat.protocol.FileEntry
import app.backseat.protocol.isSafeVideoPath

/** One video of a show. [folder] is where it goes below `Movies`: the show, and the folders inside it. */
data class Episode(val path: String, val folder: String, val name: String, val bytes: Long, val changed: Long) {
    /** Tells it apart from the others of the show, and from another version of itself. */
    val key: String get() = "$path|$bytes"
}

private val EXTENSIONS = setOf("mp4", "m4v", "mov", "mkv", "webm", "avi", "ts", "mpg", "mpeg", "3gp")

private const val DEEPEST = 6

internal fun below(path: String, name: String) = if (path.isEmpty()) name else "$path/$name"

/** Every video of [show], a folder in [root], in the order a parent would watch them. */
internal fun NasSession.episodes(root: String, show: String, goOn: () -> Unit = {}): List<Episode> {
    val found = mutableListOf<Episode>()
    fun look(path: String, folder: String, depth: Int) {
        goOn()
        val (folders, files) = list(path).filterNot { it.name.startsWith('.') }.partition { it.folder }
        files.filter { it.bytes > 0 && it.name.substringAfterLast('.', "").lowercase() in EXTENSIONS && isSafeVideoPath(folder, it.name) }
            .mapTo(found) { Episode(below(path, it.name), folder, it.name, it.bytes, it.changed) }
        if (depth < DEEPEST) folders.forEach { look(below(path, it.name), "$folder/${it.name}", depth + 1) }
    }
    look(below(root, show), show, 0)
    return found.sortedWith { a, b -> inOrder(a.path, b.path) }
}

private val PARTS = Regex("\\d+|\\D+")

/** As people count: "Episode 2" before "Episode 10". */
internal fun inOrder(a: String, b: String): Int {
    val left = PARTS.findAll(a.lowercase()).map { it.value }.toList()
    val right = PARTS.findAll(b.lowercase()).map { it.value }.toList()
    for ((x, y) in left.zip(right)) {
        val both = if (x[0].isDigit() && y[0].isDigit()) x.toBigInteger().compareTo(y.toBigInteger()) else x.compareTo(y)
        if (both != 0) return both
    }
    return (left.size - right.size).takeIf { it != 0 } ?: a.compareTo(b)
}

/** The player's own videos, to see at a glance which episodes are there: by name and size. */
internal class Here(files: List<FileEntry>) {
    private val named = files.mapTo(HashSet()) { it.name to it.bytes }
    private val marks = files.mapTo(HashSet()) { it.mark }
    fun has(episode: Episode) = (episode.name to episode.bytes) in named
    fun has(mark: String) = mark in marks
}
