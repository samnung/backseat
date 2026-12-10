package app.backseat.child.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.backseat.child.ble.BluetoothRemote
import app.backseat.child.ble.BluetoothRemotes
import app.backseat.child.core.StateStore
import app.backseat.protocol.BRIGHTNESS_MAX

/**
 * [StateStore] in one SharedPreferences file. Every write uses `apply()`: memory is updated at once
 * and the disk write happens off the calling thread.
 */
class PrefsStateStore(context: Context) : StateStore {

    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    init {
        // Earlier versions kept the videos the player failed on here, for good. They are kept for the
        // process only now; a set left from before is dropped, so those videos can be played again.
        if (prefs.contains(LEGACY_UNPLAYABLE)) write { remove(LEGACY_UNPLAYABLE) }
    }

    override fun position(id: String): Long = prefs.getLong(POSITION + id, 0L)

    override fun setPosition(id: String, ms: Long) = write { putLong(POSITION + id, ms) }

    override fun positions(): Map<String, Long> =
        prefs.all.mapNotNull { (key, value) ->
            if (key.startsWith(POSITION) && value is Long) key.removePrefix(POSITION) to value else null
        }.toMap()

    override var lastVideoId: String?
        get() = prefs.getString(LAST_VIDEO, null)
        set(value) = write { putString(LAST_VIDEO, value) }

    override var locked: Boolean
        get() = prefs.getBoolean(LOCKED, false)
        set(value) = write { putBoolean(LOCKED, value) }

    override var pin: String?
        get() = prefs.getString(PIN, null)
        set(value) = write { putString(PIN, value) }

    override var useBackCamera: Boolean
        get() = prefs.getBoolean(BACK_CAMERA, false)
        set(value) = write { putBoolean(BACK_CAMERA, value) }

    override var sideInsetDp: Int
        get() = prefs.getInt(SIDE_INSET, DEFAULT_SIDE_INSET_DP)
        set(value) = write { putInt(SIDE_INSET, value) }

    override var setupCompletedOnce: Boolean
        get() = prefs.getBoolean(SETUP_DONE_ONCE, false)
        set(value) = write { putBoolean(SETUP_DONE_ONCE, value) }

    override var brightness: Int
        get() = prefs.getInt(BRIGHTNESS, BRIGHTNESS_MAX)
        set(value) = write { putInt(BRIGHTNESS, value) }

    override var bluetoothRemotes: List<BluetoothRemote>
        get() = BluetoothRemotes.decode(prefs.getString(BLUETOOTH_REMOTES, null))
        set(value) = write { putString(BLUETOOTH_REMOTES, BluetoothRemotes.encode(value)) }

    /** `commit = false`: `apply()`, an asynchronous disk write. */
    private inline fun write(change: SharedPreferences.Editor.() -> Unit) = prefs.edit(commit = false, action = change)

    private companion object {
        const val FILE = "backseat_state"
        const val POSITION = "position:"
        const val LAST_VIDEO = "last_video_id"
        const val LOCKED = "locked"
        const val PIN = "pin"
        const val BACK_CAMERA = "use_back_camera"
        const val LEGACY_UNPLAYABLE = "unplayable"
        const val BRIGHTNESS = "brightness"
        const val SETUP_DONE_ONCE = "setup_completed_once"
        const val SIDE_INSET = "side_inset_dp"
        const val BLUETOOTH_REMOTES = "bluetooth_remotes"
        const val DEFAULT_SIDE_INSET_DP = 96
    }
}
