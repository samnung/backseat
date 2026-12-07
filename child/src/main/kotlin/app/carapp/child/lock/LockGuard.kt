package app.carapp.child.lock

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import app.carapp.child.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/**
 * Brings [MainActivity] back to the front while locked, after the child left it (Home, Recents, the
 * notification shade). Lives in the service, so it outlives the activity; runs on [scope]'s thread,
 * the main thread. The timing is [RelaunchSchedule]'s.
 *
 * Starting an activity from the background needs the "display over other apps" permission on
 * Android 13. Without it every start is still tried, and the missing permission is logged once.
 */
class LockGuard(private val context: Context, scope: CoroutineScope, locked: StateFlow<Boolean>) {

    private val schedule = RelaunchSchedule(
        scope,
        locked,
        relaunch = ::relaunch,
        onError = { Log.w(TAG, "cannot bring the app back", it) },
    )
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private var warned = false

    /** The activity lost focus or stopped. Ignored when not locked. */
    fun activityLeft() = schedule.activityLeft()

    /** The activity is resumed and has focus. */
    fun activityBack() = schedule.activityBack()

    private fun relaunch() {
        // With the screen off or the keyguard up the activity cannot come to the front: wait for the next try.
        if (!power.isInteractive || keyguard.isKeyguardLocked) return
        if (!warned && !Settings.canDrawOverlays(context)) {
            warned = true
            Log.w(TAG, "\"Display over other apps\" is not allowed: the app may not come back while locked")
        }
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    private companion object {
        const val TAG = "CarApp"
    }
}
