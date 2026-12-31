package app.backseat.child.nas

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * Rings [every] three hours or up to about two later while it is collected, also in a phone that sleeps,
 * where a timer would stand still. Android keeps the phone awake only until the receiver returns: [woke] is called in it.
 */
class NasAlarm(private val context: Context, private val every: Duration = 3.hours, private val woke: () -> Unit) {
    val rings: Flow<Unit> = callbackFlow {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(ACTION).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Not exact: when does not matter much, and exact alarms need a permission.
        fun set() = alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + every.inWholeMilliseconds, intent)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                woke()
                trySend(Unit)
                set()
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        set()
        awaitClose {
            alarms.cancel(intent)
            context.unregisterReceiver(receiver)
        }
    }

    private companion object {
        const val ACTION = "app.backseat.child.LOOK_AT_NAS"
    }
}
