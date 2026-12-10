package app.backseat.child.library

data class VideoFile(
    val id: String,
    val uri: String,
    val relativePath: String,
    val displayName: String,
    val durationMs: Long,
    val playable: Boolean,
)
