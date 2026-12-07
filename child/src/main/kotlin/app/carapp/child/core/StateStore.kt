package app.carapp.child.core

/** Everything that survives a restart. */
interface StateStore {
    /** Saved position of video [id], 0 if none. */
    fun position(id: String): Long
    fun setPosition(id: String, ms: Long)
    fun positions(): Map<String, Long>

    var lastVideoId: String?
    var locked: Boolean
    var pin: String?
    var useBackCamera: Boolean

    fun markUnplayable(id: String)
    fun unplayable(): Set<String>
}
