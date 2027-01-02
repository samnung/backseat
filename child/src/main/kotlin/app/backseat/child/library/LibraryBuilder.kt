package app.backseat.child.library

import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.LibrarySection
import app.backseat.protocol.VideoItem
import java.security.MessageDigest

object LibraryBuilder {

    /** First 16 hex characters of the SHA-1 of the path, so ids survive a MediaStore re-index. */
    fun videoId(relativePath: String, displayName: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest((relativePath + displayName).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    fun sectionOf(relativePath: String): String =
        relativePath.removePrefix("Movies/").trimEnd('/')

    fun title(displayName: String): String {
        val dot = displayName.lastIndexOf('.')
        return if (dot > 0) displayName.substring(0, dot) else displayName
    }

    fun build(
        files: List<VideoFile>,
        positions: Map<String, Long>,
        unplayable: Set<String>,
        lastVideoId: String?,
        revision: Int,
    ): LibraryResponse {
        val sections = files
            .groupBy { sectionOf(it.relativePath) }
            .toSortedMap(NaturalOrder)
            .map { (name, sectionFiles) ->
                LibrarySection(
                    name = name,
                    videos = sectionFiles
                        .map { file ->
                            VideoItem(
                                id = file.id,
                                title = title(file.displayName),
                                section = name,
                                durationMs = file.durationMs,
                                positionMs = positions[file.id] ?: 0L,
                                playable = file.playable && file.id !in unplayable,
                            )
                        }
                        .sortedWith(compareBy(NaturalOrder) { it.title }),
                )
            }
        val continueId = lastVideoId?.takeIf { id -> files.any { it.id == id } }
        return LibraryResponse(revision, continueId, sections)
    }

    /** Case-insensitive comparison where digit runs compare as numbers; 0 only for the same text, as a map's keys need. */
    private object NaturalOrder : Comparator<String> {
        override fun compare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                if (a[i].isDigit() && b[j].isDigit()) {
                    val iEnd = a.digitRunEnd(i)
                    val jEnd = b.digitRunEnd(j)
                    val numA = a.substring(i, iEnd).trimStart('0')
                    val numB = b.substring(j, jEnd).trimStart('0')
                    if (numA.length != numB.length) return numA.length - numB.length
                    val byValue = numA.compareTo(numB)
                    if (byValue != 0) return byValue
                    i = iEnd
                    j = jEnd
                } else {
                    val byChar = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                    if (byChar != 0) return byChar
                    i++
                    j++
                }
            }
            val byLength = (a.length - i) - (b.length - j)
            return if (byLength != 0) byLength else a.compareTo(b)
        }

        private fun String.digitRunEnd(start: Int): Int {
            var end = start
            while (end < length && this[end].isDigit()) end++
            return end
        }
    }
}
