package app.backseat.child.ui

/**
 * Names of thumbnails kept on disk, `<videoId>_<sizeBytes>_<modifiedSeconds>.jpg`: a file replaced
 * under the same name (same video id) has a new size or time, so it gets a new picture.
 */
object ThumbnailFiles {
    private const val SUFFIX = ".jpg"
    private val NAME = Regex("""^([0-9A-Za-z]+)_(\d+)_(\d+)\.jpg$""")

    fun name(videoId: String, sizeBytes: Long, modifiedSeconds: Long): String {
        require(videoId.isNotEmpty() && videoId.all { it.isLetterOrDigit() }) { "unexpected video id: $videoId" }
        return "${videoId}_${sizeBytes}_$modifiedSeconds$SUFFIX"
    }

    /** The video id a cache file belongs to, or null for anything that is not a finished cache entry. */
    fun videoIdOf(fileName: String): String? = NAME.matchEntire(fileName)?.groupValues?.get(1)

    /**
     * The files of a cache directory holding [fileNames] that should go when the library holds
     * [libraryIds]: entries of videos no longer there, and anything that is not a finished entry
     * (temporary files left by an interrupted write).
     */
    fun toPrune(fileNames: Collection<String>, libraryIds: Set<String>): List<String> =
        fileNames.filter { name -> videoIdOf(name)?.let { it !in libraryIds } ?: true }

    /** Other entries of the same video as [current] (pictures of a file since replaced). */
    fun olderVersions(fileNames: Collection<String>, current: String): List<String> {
        val id = videoIdOf(current) ?: return emptyList()
        return fileNames.filter { it != current && videoIdOf(it) == id }
    }
}
