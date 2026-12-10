package app.backseat.child.device

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import app.backseat.child.core.DeviceControls
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** The media (`STREAM_MUSIC`) volume. */
class AndroidDeviceControls(private val context: Context) : DeviceControls {

    private val audio = context.getSystemService(AudioManager::class.java)

    override val volume: Int get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)

    override val volumeMax: Int = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    /** No flags: the system volume panel stays hidden. */
    override fun setVolume(v: Int) = audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)

    /**
     * From the system's volume-changed broadcast (not public API, but sent by every Android version
     * we run on). Below API 33 there is no exported/not-exported flag to give, hence the suppression.
     */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override val volumeChanges: Flow<Int> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getIntExtra(EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
                trySend(intent.getIntExtra(EXTRA_STREAM_VALUE, volume))
            }
        }
        val filter = IntentFilter(ACTION_VOLUME_CHANGED)
        // A system broadcast: a not-exported receiver still gets it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        awaitClose { context.unregisterReceiver(receiver) }
    }

    private companion object {
        const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val EXTRA_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
    }
}
