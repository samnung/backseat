package app.carapp.child

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import app.carapp.child.core.CarController
import app.carapp.child.device.AndroidDeviceControls
import app.carapp.child.engine.ExoPlayerEngine
import app.carapp.child.library.MediaStoreVideoSource
import app.carapp.child.store.PrefsStateStore
import app.carapp.child.ui.Thumbnails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Owns the player and the [CarController] for as long as the app runs. It is started and bound by
 * [MainActivity] and keeps playing in the foreground while the activity is away.
 */
class PlayerService : Service() {

    inner class LocalBinder : Binder() {
        val controller: CarController get() = this@PlayerService.controller
        val exoPlayer: ExoPlayer get() = engine.player
        val thumbnails: Thumbnails get() = this@PlayerService.thumbnails

        /** Rescans the video library soon. */
        fun rescan() = this@PlayerService.rescan()
    }

    private val binder = LocalBinder()

    // Main.immediate: every engine call the controller makes is on the main thread, as ExoPlayer requires.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: ExoPlayerEngine
    private lateinit var controller: CarController
    private lateinit var thumbnails: Thumbnails
    private var rescanJob: Job? = null

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = rescan()
    }

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        engine = ExoPlayerEngine(this)
        controller = CarController(
            engine = engine,
            device = AndroidDeviceControls(this),
            store = PrefsStateStore(this),
            source = MediaStoreVideoSource(this),
            scope = scope,
            onError = { Log.e(TAG, "player call failed", it) },
        )
        thumbnails = Thumbnails(this, controller)
        contentResolver.registerContentObserver(VIDEOS, true, mediaObserver)
        scope.launch { controller.refreshLibrary() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(mediaObserver)
        // Cancel first: the controller's last act is to save the position, which reads the player.
        scope.cancel()
        engine.release()
        super.onDestroy()
    }

    /** Rescans after changes settle; a burst of MediaStore changes (a folder being copied) gives one scan. */
    private fun rescan() {
        rescanJob?.cancel()
        rescanJob = scope.launch {
            delay(RESCAN_DELAY_MS)
            controller.refreshLibrary()
        }
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // A restart from the background may not go foreground; the service still runs, and the
            // activity starts it again in the foreground the next time it opens.
            Log.e(TAG, "cannot start in the foreground", e)
        }
    }

    private companion object {
        const val TAG = "CarApp"
        const val CHANNEL = "playback"
        const val NOTIFICATION_ID = 1
        const val RESCAN_DELAY_MS = 500L
        val VIDEOS = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    }
}
