package app.backseat.child.core

import app.backseat.child.ble.BluetoothRemote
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

    /** Space kept clear at each side of the screen, in dp (the zip ties holding the phone cross the display there). */
    var sideInsetDp: Int

    /** Setup has had every row done at least once; from then on only a missing PIN or video permission brings it back. */
    var setupCompletedOnce: Boolean

    /** The window brightness a parent chose, 0..[app.backseat.protocol.BRIGHTNESS_MAX]; Sleep's black is never stored. */
    var brightness: Int

    /** The remotes a parent added for Bluetooth, in the order added; see [app.backseat.child.ble.BleLink]. */
    var bluetoothRemotes: List<BluetoothRemote>

    /** The remotes paired with a code, in the order added; see [app.backseat.child.pairing.RemoteRegistry]. */
    var remotes: List<PairedRemote>

    /** This player's id, as it gives it to the remotes it pairs with: made on first read, then kept. */
    val playerId: String
}
