package app.carapp.child.lock

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import app.carapp.child.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/**
 * Brings [MainActivity] back to the front while locked and the activity is away (Recents, another app,
 * the notification shade, a system dialog), including when the lock arrives while it is away. Lives in
 * the service, so it outlives the activity; runs on [scope]'s thread, the main thread. The timing is
 * [RelaunchSchedule]'s; it is paused while the screen is off.
 *
 * Starting an activity from the background needs the "display over other apps" permission on
 * Android 13. Without it every start is still tried, and the missing permission is logged once.
 */
class LockGuard(private val context: Context, scope: CoroutineScope, locked: StateFlow<Boolean>) {

    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val schedule = RelaunchSchedule(
        scope,
        locked,
        relaunch = ::relaunch,
        onStillAway = { Log.w(TAG, "lock: still not in front after $it relaunches") },
        onError = { Log.w(TAG, "cannot bring the app back", it) },
        screenOn = power.isInteractive,
    )
    private var warned = false

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> schedule.screenChanged(on = true)
                Intent.ACTION_SCREEN_OFF -> schedule.screenChanged(on = false)
            }
        }
    }

    init {
        // System broadcasts reach a not-exported receiver; it runs on the main thread, like the schedule.
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(context, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** The activity lost focus or stopped. Reported whether locked or not; costs nothing while unlocked. */
    fun activityLeft() = schedule.activityLeft()

    /** The activity is resumed and has focus. */
    fun activityBack() = schedule.activityBack()

    /** Stops listening for the screen; the schedule ends with the service's scope. */
    fun close() = context.unregisterReceiver(screen)

    private fun relaunch() {
        // With the keyguard up (or the screen off before its broadcast arrived) the activity cannot come
        // to the front: wait for the next try.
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
