package app.backseat.remote

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.content.edit

private const val PREFERENCES = "remote"
private const val LAST_HOST_KEY = "lastHost"

/** Where Bluetooth version 1 kept the system-paired player; pairing by code replaced it. */
private const val OLD_PAIRED_PLAYER_KEY = "pairedPlayer"

/** The last host, in the app's own preferences file (the key iOS uses in UserDefaults). */
class PreferencesHostStore(context: Context) : HostStore {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    init {
        if (preferences.contains(OLD_PAIRED_PLAYER_KEY)) preferences.edit { remove(OLD_PAIRED_PLAYER_KEY) }
    }

    override var lastHost: String?
        get() = preferences.getString(LAST_HOST_KEY, null)
        set(value) = put(LAST_HOST_KEY, value)

    private fun put(key: String, value: String?) {
        preferences.edit { if (value == null) remove(key) else putString(key, value) }
    }
}

/**
 * A short, firm tick through the view's haptic feedback: no permission, and it follows the phone's
 * "touch feedback" setting. `VIRTUAL_KEY` is the system's own key-press tick.
 */
class ViewHaptics(private val view: View) : Haptics {
    override fun tick() {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
}

/** Keeps the screen on while the window is shown and this is on; nothing is held once the window is gone. */
class WindowKeepAwake(private val window: Window) : KeepAwake {
    override fun set(on: Boolean) {
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
