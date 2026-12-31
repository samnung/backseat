package app.backseat.child.store

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import app.backseat.child.core.StateStore
import app.backseat.child.pairing.PairedRemote
import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.secure.PairingWire

/**
 * [StateStore] in one SharedPreferences file. Most writes use `apply()`: memory is updated at once and
 * the disk write happens off the calling thread. The paired remotes and the player's id are written
 * with `commit()` instead, on the calling thread: a remote removed must never come back after the
 * process dies (see [StoredRemotes]), and remotes know their player by its id. Both are one small key,
 * written rarely: when a remote is added (the server's or Bluetooth's thread), removed (the main thread,
 * from parent settings), and the id once in the player's life. The paired remotes are kept encrypted by
 * [vault].
 */
class PrefsStateStore(context: Context, vault: KeyVault = KeystoreVault()) : StateStore {

    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val storedRemotes = StoredRemotes(vault) { Log.w(TAG, it) }

    init {
        // Earlier versions kept the videos the player failed on here, for good. They are kept for the
        // process only now; a set left from before is dropped, so those videos can be played again.
        if (prefs.contains(LEGACY_UNPLAYABLE)) write { remove(LEGACY_UNPLAYABLE) }
        // The Bluetooth allow-list of earlier versions: remotes now pair with a code, on both links.
        if (prefs.contains(LEGACY_BLUETOOTH_REMOTES)) write { remove(LEGACY_BLUETOOTH_REMOTES) }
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

    override var night: Boolean
        get() = prefs.getBoolean(NIGHT, false)
        set(value) = write { putBoolean(NIGHT, value) }

    override var sideInsetDp: Int
        get() = prefs.getInt(SIDE_INSET, DEFAULT_SIDE_INSET_DP)
        set(value) = write { putInt(SIDE_INSET, value) }

    override var setupCompletedOnce: Boolean
        get() = prefs.getBoolean(SETUP_DONE_ONCE, false)
        set(value) = write { putBoolean(SETUP_DONE_ONCE, value) }

    override var brightness: Int
        get() = prefs.getInt(BRIGHTNESS, BRIGHTNESS_MAX)
        set(value) = write { putInt(BRIGHTNESS, value) }

    override var saveBattery: Boolean
        get() = prefs.getBoolean(SAVE_BATTERY, true)
        set(value) = write { putBoolean(SAVE_BATTERY, value) }

    override var remotes: List<PairedRemote>
        get() = storedRemotes.read(prefs.getString(REMOTES, null))
        set(value) {
            val text = storedRemotes.write(value)
            writeNow { if (text == null) remove(REMOTES) else putString(REMOTES, text) }
        }

    // Synchronized so two first reads at once cannot make two ids.
    override val playerId: String
        get() = synchronized(this) {
            prefs.getString(PLAYER_ID, null)?.takeIf(PairingWire::isId)
                ?: PairingWire.newId().also { id -> writeNow { putString(PLAYER_ID, id) } }
        }

    /** `commit = false`: `apply()`, an asynchronous disk write. */
    private inline fun write(change: SharedPreferences.Editor.() -> Unit) = prefs.edit(commit = false, action = change)

    /**
     * `commit = true`: on disk when this returns. A failed commit is only logged: memory has the change
     * anyway, and the next write of the key tries again.
     */
    private inline fun writeNow(change: SharedPreferences.Editor.() -> Unit) {
        val editor = prefs.edit()
        editor.change()
        if (!editor.commit()) Log.w(TAG, "a write did not reach the disk")
    }

    private companion object {
        const val FILE = "backseat_state"
        const val POSITION = "position:"
        const val LAST_VIDEO = "last_video_id"
        const val LOCKED = "locked"
        const val PIN = "pin"
        const val BACK_CAMERA = "use_back_camera"
        const val NIGHT = "night"
        const val LEGACY_UNPLAYABLE = "unplayable"
        const val BRIGHTNESS = "brightness"
        const val SETUP_DONE_ONCE = "setup_completed_once"
        const val SIDE_INSET = "side_inset_dp"
        const val LEGACY_BLUETOOTH_REMOTES = "bluetooth_remotes"
        const val SAVE_BATTERY = "save_battery"
        const val REMOTES = "remotes"
        const val PLAYER_ID = "player_id"
        const val TAG = "Backseat"
        const val DEFAULT_SIDE_INSET_DP = 96
    }
}
