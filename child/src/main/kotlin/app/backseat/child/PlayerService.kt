package app.backseat.child

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.exoplayer.ExoPlayer
import app.backseat.child.ble.AndroidBlePort
import app.backseat.child.ble.BleLink
import app.backseat.child.camera.CameraStreamer
import app.backseat.child.core.CarController
import app.backseat.child.core.StateStore
import app.backseat.child.device.AndroidBattery
import app.backseat.child.device.AndroidDeviceControls
import app.backseat.child.engine.ExoPlayerEngine
import app.backseat.child.library.InboxTurn
import app.backseat.child.library.MediaStoreVideoFiles
import app.backseat.child.library.MediaStoreVideoInbox
import app.backseat.child.library.MediaStoreVideoSource
import app.backseat.child.lock.LockGuard
import app.backseat.child.nas.FreeWifi
import app.backseat.child.nas.NasAlarm
import app.backseat.child.nas.NasDesk
import app.backseat.child.nas.NasFetcher
import app.backseat.child.nas.NasFinder
import app.backseat.child.nas.SmbNas
import app.backseat.child.nas.nasGate
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.PairingMode
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.child.power.StayAwake
import app.backseat.child.power.keepsAwake
import app.backseat.child.server.Nsd
import app.backseat.child.server.RemoteServer
import app.backseat.child.sound.AndroidRecording
import app.backseat.child.sound.Microphone
import app.backseat.child.store.PrefsNasStore
import app.backseat.child.store.PrefsStateStore
import app.backseat.child.ui.Thumbnails
import javax.net.SocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Owns the player and the [CarController] for as long as the app runs. It is started and bound by
 * [MainActivity] and keeps playing in the foreground while the activity is away.
 *
 * It also owns the camera feed and the microphone, which must keep running with the screen off. It
 * starts in the foreground as media playback only (with the camera or microphone type and without its
 * permission, Android 14+ throws); once a permission is granted and the activity is in front, it adds
 * the type.
 */
class PlayerService : Service() {

    inner class LocalBinder : Binder() {
        val controller: CarController get() = this@PlayerService.controller
        val exoPlayer: ExoPlayer get() = engine.player
        val thumbnails: Thumbnails get() = this@PlayerService.thumbnails

        /** False until the first library scan has been applied, so the screen can wait instead of showing "empty". */
        val libraryLoaded: StateFlow<Boolean> get() = this@PlayerService.libraryLoaded

        /** Rescans the video library soon. */
        fun rescan() = this@PlayerService.rescan()

        /** Brings the activity back while locked; the activity reports to it. */
        val lockGuard: LockGuard get() = this@PlayerService.lockGuard

        /** The saved settings, for the setup and parent settings screens. */
        val store: StateStore get() = this@PlayerService.store

        /**
         * The activity is in front: the one moment the camera and the microphone may be added to the
         * foreground types (never from the background). Does nothing without their permissions, or once added.
         * Also starts Bluetooth remotes if a permission for them was granted meanwhile.
         */
        fun appInFront() = this@PlayerService.addCaptureToForeground()

        /** The display's rotation while the activity is in front, so the camera knows how the phone is mounted. */
        fun displayRotation(rotation: Int) = this@PlayerService.camera.displayRotationSeen(rotation)

        /** Whether the phone may sleep while nothing goes on, for parent settings. */
        val saveBattery: StateFlow<Boolean> get() = this@PlayerService.saveBattery
        fun saveBattery(on: Boolean) {
            store.saveBattery = on
            this@PlayerService.saveBattery.value = on
        }

        /** The remotes paired with a code, for parent settings. */
        val remotes: RemoteRegistry get() = this@PlayerService.remotes

        /** Pairing mode and its code, for parent settings. */
        val pairing: PairingDesk get() = this@PlayerService.pairing

        /** The phone has Bluetooth LE, so remotes can reach the player that way too; for parent settings. */
        val hasBluetooth: Boolean get() = this@PlayerService.bleLink != null

        /** Bluetooth is on; always false without Bluetooth LE. */
        val bluetoothOn: StateFlow<Boolean> get() = this@PlayerService.blePort?.enabled ?: NO_BLUETOOTH
    }

    private val binder = LocalBinder()

    // Main.immediate: every engine call the controller makes is on the main thread, as ExoPlayer requires.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var engine: ExoPlayerEngine
    private lateinit var videoFiles: MediaStoreVideoFiles
    private lateinit var controller: CarController
    private lateinit var thumbnails: Thumbnails
    private lateinit var lockGuard: LockGuard
    private lateinit var store: StateStore
    private lateinit var remotes: RemoteRegistry
    private lateinit var pairing: PairingDesk
    private lateinit var camera: CameraStreamer

    /** Runs only while a remote listens, and only offered once its foreground type is there. */
    private val microphone = Microphone({ AndroidRecording() }, scope, Dispatchers.IO, log = { Log.w(TAG, it) })

    /** The camera and microphone among the foreground types so far. */
    private var captureTypes = 0

    /** The camera's lifecycle: resumed from [onCreate] to [onDestroy], so CameraX lets go of the camera with the service. */
    private val cameraLifecycle = object : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }
    private var rescanJob: Job? = null
    private val libraryLoaded = MutableStateFlow(false)
    private var server: RemoteServer? = null
    private var serverJob: Job? = null
    private var nsd: Nsd? = null
    private var freeWifi: FreeWifi? = null
    private val inboxTurn = InboxTurn()
    private lateinit var stayAwake: StayAwake
    private val saveBattery = MutableStateFlow(true)
    private val screenOn = MutableStateFlow(true)
    private var blePort: AndroidBlePort? = null
    private var bleLink: BleLink? = null

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = rescan()
    }

    /** The screen turning on and off, by whatever cause; both listeners live on the main thread. */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> screenChanged(on = true)
                Intent.ACTION_SCREEN_OFF -> screenChanged(on = false)
            }
        }
    }
    private var screenReceiverRegistered = false

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        engine = ExoPlayerEngine(this)
        store = PrefsStateStore(this)
        // One registry and one desk for every link, so pairing and removal hold everywhere at once.
        remotes = RemoteRegistry(store)
        pairing = PairingDesk(remotes, scope, clock = SystemClock::elapsedRealtime)
        cameraLifecycle.registry.currentState = Lifecycle.State.RESUMED
        camera = CameraStreamer(this, cameraLifecycle)
        val videoSource = MediaStoreVideoSource(this)
        videoFiles = MediaStoreVideoFiles(this, videoSource)
        controller = CarController(
            engine = engine,
            device = AndroidDeviceControls(this),
            store = store,
            source = videoSource,
            camera = camera,
            scope = scope,
            onError = { Log.e(TAG, "player call failed", it) },
            // Collected in this service's scope: the receiver goes when the scope is cancelled in onDestroy.
            battery = AndroidBattery(this),
            filesAvailable = true,
            takesFiles = true,
            fetchesFromNas = true,
        )
        thumbnails = Thumbnails(this, controller)
        val locked = controller.state.map { it.locked }.stateIn(scope, SharingStarted.Eagerly, controller.state.value.locked)
        lockGuard = LockGuard(this, scope, locked)
        watchScreen()
        scope.launch { controller.wakeRequests.collect { wakeScreen() } }
        contentResolver.registerContentObserver(VIDEOS, true, mediaObserver)
        scope.launch {
            controller.refreshLibrary()
            libraryLoaded.value = true
        }
        saveBattery.value = store.saveBattery
        stayAwake = StayAwake(scope, SystemClock::elapsedRealtime, hold = holdPhoneAwake())
        val nas = startNas()
        startServer(nas)
        nsd = Nsd(this).also { it.start() }
        startBluetooth()
        watchWhatGoesOn(nas)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start (from startForegroundService, or a sticky restart) must go foreground; if
        // onCreate could not (a restart from the background), this is where it catches up.
        startInForeground()
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        contentResolver.unregisterContentObserver(mediaObserver)
        // The network goes first, while the controller is still there; then cancel the scope:
        // the controller's last act is to save the position, which reads the player.
        nsd?.stop()
        bleLink?.stop()
        freeWifi?.stop()
        runBlocking { serverJob?.cancelAndJoin() }
        server?.stop()
        scope.cancel()
        if (::camera.isInitialized) camera.close()
        if (cameraLifecycle.registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            cameraLifecycle.registry.currentState = Lifecycle.State.DESTROYED
        }
        if (::engine.isInitialized) engine.release() // onCreate may have failed before creating it
        if (::thumbnails.isInitialized) thumbnails.close()
        if (screenReceiverRegistered) unregisterReceiver(screen)
        if (::stayAwake.isInitialized) stayAwake.close()
        super.onDestroy()
    }

    /** Fetches shows from the NAS while the phone is on the home Wi-Fi and nobody needs the player. */
    private fun startNas(): NasDesk {
        val wifi = FreeWifi(this).also { it.start() }
        freeWifi = wifi
        val finder = NasFinder(this)
        val alarms = MutableSharedFlow<Unit>()
        val fetcher = NasFetcher(
            nas = SmbNas { wifi.network.value?.socketFactory ?: SocketFactory.getDefault() },
            store = PrefsNasStore(this),
            files = videoFiles,
            inbox = MediaStoreVideoInbox(this),
            turn = inboxTurn,
            gate = combine(controller.state, microphone.listenedTo, wifi.network) { state, listenedTo, network ->
                nasGate(state, listenedTo, freeWifi = network != null)
            }.distinctUntilChanged(),
            again = merge(wifi.network.filterNotNull().map { stayAwake.touch() }, alarms),
            io = Dispatchers.IO,
            find = finder::find,
            log = { Log.w(TAG, it) },
        )
        scope.launch(Dispatchers.Default) { fetcher.run() }
        // New episodes come by themselves, but the phone is only woken for them if somebody wants any.
        val alarm = NasAlarm(this, woke = stayAwake::touch)
        scope.launch {
            fetcher.status.map { status -> status.shows.any { it.wanted } }.distinctUntilChanged()
                .collectLatest { wanted -> if (wanted) alarm.rings.collect { alarms.emit(it) } }
        }
        return NasDesk(fetcher, finder::find)
    }

    /** Starts the remote server; if the port is taken, tries again every few seconds. The player does not wait for it. */
    private fun startServer(nas: NasDesk) {
        val remote = RemoteServer(
            controller, camera, controller.cameraWatchers,
            thumb = { thumbnails.jpeg(it) },
            registry = remotes,
            desk = pairing,
            log = { Log.w(TAG, it) },
            sound = microphone,
            files = videoFiles,
            inbox = MediaStoreVideoInbox(this),
            inboxTurn = inboxTurn,
            nas = nas,
            asked = stayAwake::touch,
        )
        server = remote
        serverJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    remote.start()
                    Log.i(TAG, "remote server listening")
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "remote server cannot start, retrying", e)
                }
                delay(SERVER_RETRY_MS)
            }
        }
    }

    /**
     * Serves Bluetooth remotes next to the Wi-Fi server, on a phone with Bluetooth LE. The port waits by
     * itself for Bluetooth to be on and for the permissions ([LocalBinder.appInFront] tries again).
     * Nothing here can affect playback or the Wi-Fi remote: every Bluetooth call is guarded.
     */
    private fun startBluetooth() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) return
        val port = AndroidBlePort(this, log = { Log.i(TAG, it) })
        // One coroutine at a time, as BleLink needs; off the main thread, which plays the video.
        val bleScope = CoroutineScope(scope.coroutineContext + Dispatchers.Default.limitedParallelism(1))
        val link = BleLink(port, controller, remotes, pairing, bleScope, log = { Log.i(TAG, it) }, asked = stayAwake::touch)
        blePort = port
        bleLink = link
        try {
            link.start()
        } catch (e: Exception) {
            Log.e(TAG, "Bluetooth remotes cannot start", e)
        }
    }

    // Up to Android 13 the only Wi-Fi lock mode that holds with the screen off; from Android 14 on none does.
    @Suppress("DEPRECATION")
    private fun holdPhoneAwake(): (Boolean) -> Unit {
        val wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "backseat:remote")
        val processor = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "backseat:remote")
        return { hold ->
            Log.i(TAG, if (hold) "power: keeping the phone awake" else "power: the phone may sleep")
            if (hold) {
                processor.acquire()
                wifi.acquire()
            } else {
                wifi.release()
                processor.release()
            }
        }
    }

    /**
     * Tells [stayAwake] what goes on. The camera and the microphone are not among it: they only run for a
     * remote that is connected. A remote wakes the sleeping phone by connecting, over Wi-Fi or Bluetooth.
     */
    private fun watchWhatGoesOn(nas: NasDesk) {
        val busy = combine(
            listOf(
                saveBattery.map { !it },
                screenOn,
                controller.state.map { it.keepsAwake },
                server?.sessions?.map { it > 0 } ?: flowOf(false),
                bleLink?.sessions?.map { it > 0 } ?: flowOf(false),
                pairing.mode.map { it is PairingMode.Open },
                nas.status.map { it.keepsAwake },
            ),
        ) { reasons -> reasons.any { it } }
        scope.launch {
            combine(busy, controller.state.map { it.sleeping }, ::Pair).distinctUntilChanged()
                .collect { (busy, sleeping) -> stayAwake.now(busy, sleeping) }
        }
    }

    /**
     * A play command from a remote: if the screen is off, turns it on and brings the activity up
     * (over the keyguard: the activity shows when locked). With the screen on it does nothing.
     */
    // SCREEN_BRIGHT_WAKE_LOCK is deprecated in favour of FLAG_KEEP_SCREEN_ON, which only keeps a screen
    // on; with ACQUIRE_CAUSES_WAKEUP it is still how a service turns the screen on.
    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        val power = getSystemService(PowerManager::class.java)
        if (power.isInteractive) return
        power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "backseat:wake")
            .acquire(WAKE_MS)
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            )
        } catch (e: Exception) {
            Log.w(TAG, "cannot bring the app up", e)
        }
    }

    private fun watchScreen() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // System broadcasts reach a not-exported receiver; it runs on the main thread.
        ContextCompat.registerReceiver(this, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiverRegistered = true
        screenOn.value = getSystemService(PowerManager::class.java).isInteractive
        controller.onScreenChanged(screenOn.value)
    }

    private fun screenChanged(on: Boolean) {
        screenOn.value = on
        lockGuard.screenChanged(on)
        controller.onScreenChanged(on)
    }

    /** Rescans after changes settle; a burst of MediaStore changes (a folder being copied) gives one scan. */
    private fun rescan() {
        rescanJob?.cancel()
        rescanJob = scope.launch {
            delay(RESCAN_DELAY_MS)
            controller.refreshLibrary()
        }
    }

    /** See [LocalBinder.appInFront]. */
    private fun addCaptureToForeground() {
        blePort?.refresh() // a Bluetooth permission may have been granted meanwhile
        addToForeground(Manifest.permission.CAMERA, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        addToForeground(Manifest.permission.RECORD_AUDIO, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        controller.onSoundAvailable(captureTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0)
    }

    /** One at a time, so one that is refused does not take the other with it. */
    private fun addToForeground(permission: String, type: Int) {
        if (captureTypes and type != 0) return
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) return
        val before = captureTypes
        captureTypes = before or type
        if (!startInForeground()) captureTypes = before // stays as it was; logged
    }

    /** Goes (or stays) in the foreground, with the types [addCaptureToForeground] added. False if refused. */
    private fun startInForeground(): Boolean {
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
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or captureTypes
        return try {
            startForeground(NOTIFICATION_ID, notification, types)
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // A restart from the background may not go foreground. The service still runs, and the
            // next startForegroundService (when the activity opens) reaches onStartCommand, which
            // calls this again.
            Log.e(TAG, "cannot start in the foreground", e)
            false
        } catch (e: SecurityException) {
            // The camera or microphone type without its permission, or without the app in front (Android 14+).
            Log.w(TAG, "cannot add a type to the foreground service", e)
            false
        }
    }

    private companion object {
        const val TAG = "Backseat"
        const val CHANNEL = "playback"
        const val NOTIFICATION_ID = 1
        const val RESCAN_DELAY_MS = 500L
        const val SERVER_RETRY_MS = 5_000L
        const val WAKE_MS = 3_000L
        val NO_BLUETOOTH: StateFlow<Boolean> = MutableStateFlow(false)
        val VIDEOS = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    }
}
