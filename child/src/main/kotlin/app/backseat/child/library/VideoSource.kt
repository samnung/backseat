package app.backseat.child.library

interface VideoSource {
    /** Every video there is; throws [java.io.IOException] when they cannot be read, which is not the same as none. */
    suspend fun scan(): List<VideoFile>
}
