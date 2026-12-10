package app.backseat.child.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import app.backseat.child.core.Battery
import app.backseat.child.core.BatteryStatus
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The battery, from the system's sticky [Intent.ACTION_BATTERY_CHANGED] broadcast: registering returns
 * the last one, so the level is known at once, and the receiver then follows every change. It is
 * registered while the flow is collected (the player service's life) and needs no permission.
 */
class AndroidBattery(private val context: Context) : Battery {

    override val status: Flow<BatteryStatus> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(intent.toStatus())
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        // A system broadcast: a not-exported receiver still gets it.
        val last = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        last?.let { trySend(it.toStatus()) }
        awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged() // the broadcast also comes for temperature and voltage

    private fun Intent.toStatus() = BatteryStatus.of(
        level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1),
        scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1),
        plugged = getIntExtra(BatteryManager.EXTRA_PLUGGED, 0),
    )
}
