package app.backseat.child.library

interface VideoSource {
    suspend fun scan(): List<VideoFile>
}
