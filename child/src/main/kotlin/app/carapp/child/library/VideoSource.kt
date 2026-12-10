package app.carapp.child.library

interface VideoSource {
    suspend fun scan(): List<VideoFile>
}
