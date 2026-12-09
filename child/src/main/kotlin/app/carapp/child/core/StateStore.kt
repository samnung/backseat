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

    /** Space kept clear at each side of the screen, in dp (the zip ties holding the phone cross the display there). */
    var sideInsetDp: Int

    /** The window brightness a parent chose, 0..[app.carapp.protocol.BRIGHTNESS_MAX]; Sleep's black is never stored. */
    var brightness: Int
}
