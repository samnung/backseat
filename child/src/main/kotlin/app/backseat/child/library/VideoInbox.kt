package app.backseat.child.library

/** Where videos sent by a remote (`/v3/files`) come in. Used by one remote at a time. */
interface VideoInbox {
    /** Room left on the phone, in bytes. */
    fun freeBytes(): Long

    /**
     * The video known by [mark], with what came of it earlier, or a new one; null when it is refused (its
     * name is not a video's). Nobody sees it before [IncomingVideo.keep].
     */
    suspend fun open(mark: String, folder: String, name: String): IncomingVideo?
}

/** A video on its way in. Its calls block, and throw [java.io.IOException] when the storage does. */
interface IncomingVideo : OpenVideo {
    /** How many of its bytes are here. */
    val have: Long

    /** Adds bytes at the end. */
    fun add(bytes: ByteArray)

    /** It is whole: from now on it is one of the player's videos, under a free name. Call [close] after it too. */
    fun keep()

    /** It is no good: nothing of it stays. */
    fun discard()
}
