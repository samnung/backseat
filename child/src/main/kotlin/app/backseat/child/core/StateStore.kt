package app.backseat.child.core

import app.backseat.child.pairing.PairedRemote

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

    /** The camera's night setting, as a remote left it. */
    var night: Boolean

    /** Space kept clear at each side of the screen, in dp (the zip ties holding the phone cross the display there). */
    var sideInsetDp: Int

    /** Setup has had every row done at least once; from then on only a missing PIN or video permission brings it back. */
    var setupCompletedOnce: Boolean

    /** The window brightness a parent chose, 0..[app.backseat.protocol.BRIGHTNESS_MAX]; Sleep's black and its light are never stored. */
    var brightness: Int

    /** Let the phone sleep while nothing goes on; otherwise the player keeps it awake for as long as it runs. */
    var saveBattery: Boolean

    /** The remotes paired with a code, in the order added; see [app.backseat.child.pairing.RemoteRegistry]. */
    var remotes: List<PairedRemote>

    /** This player's id, as it gives it to the remotes it pairs with: made on first read, then kept. */
    val playerId: String
}
