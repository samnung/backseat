package app.backseat.child.library

data class VideoFile(
    val id: String,
    val uri: String,
    val relativePath: String,
    val displayName: String,
    val durationMs: Long,
    val playable: Boolean,
    val bytes: Long = 0,
    /** When the file last changed, in seconds; only ever compared with itself. */
    val changedS: Long = 0,
)
