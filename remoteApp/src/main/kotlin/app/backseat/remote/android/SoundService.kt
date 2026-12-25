package app.backseat.remote.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import app.backseat.remote.SoundStatus

/**
 * Tells Android that the car can be heard, so the app goes on with the phone locked, and shows it: the
 * ongoing notification says whether anything is heard, and turns the sound off. The sound itself is the
 * activity's remote's; without the activity there is none, so the service ends with it.
 */
class SoundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel(this)
        val notification = notification(this, intent?.getStringExtra(EXTRA_SOUND)?.let(SoundStatus::valueOf))
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: IllegalStateException) {
            // Left within the moment between the press and this. The sound goes on for as long as Android lets it.
            Log.w("Backseat", "sound: no foreground service", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    companion object {
        /** Sent by the notification's button, to this app only. */
        const val ACTION_TURN_OFF = "app.backseat.remote.TURN_SOUND_OFF"
        private const val EXTRA_SOUND = "sound"
        private const val CHANNEL = "sound"
        private const val NOTIFICATION_ID = 1

        /** Call while the activity is in front; one that runs already just goes on. */
        fun start(context: Context, sound: SoundStatus?) {
            context.startForegroundService(Intent(context, SoundService::class.java).putExtra(EXTRA_SOUND, sound?.name))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SoundService::class.java))
            // One shown while Android refused the service belongs to nobody and would stay.
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }

        /** Says in the notification whether the car is heard. Without the permission for notifications nothing is shown. */
        fun show(context: Context, sound: SoundStatus?) =
            context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(context, sound))

        private fun createChannel(context: Context) = context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            // Low: it makes no sound of its own over the car's.
            NotificationChannel(CHANNEL, context.getString(R.string.sound_channel), NotificationManager.IMPORTANCE_LOW),
        )

        private fun notification(context: Context, sound: SoundStatus?): Notification {
            val open = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val off = PendingIntent.getBroadcast(
                context, 0, Intent(ACTION_TURN_OFF).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE,
            )
            val title = when (sound) {
                SoundStatus.Muted -> R.string.sound_muted
                SoundStatus.Lost -> R.string.sound_lost
                else -> R.string.sound_on
            }
            return Notification.Builder(context, CHANNEL)
                .setContentTitle(context.getString(title))
                .setSmallIcon(R.drawable.ic_sound)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.sound_turn_off), off).build())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .build()
        }
    }
}
