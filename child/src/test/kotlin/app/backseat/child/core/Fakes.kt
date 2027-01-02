package app.backseat.child.core

import app.backseat.child.camera.CameraFeed
import app.backseat.child.sound.SoundFeed
import app.backseat.child.library.VideoFile
import app.backseat.child.library.VideoSource
import app.backseat.child.pairing.PairedRemote
import app.backseat.protocol.BRIGHTNESS_MAX
import java.io.IOException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

class FakeEngine : PlayerEngine {
    private val _events = MutableSharedFlow<EngineEvent>(extraBufferCapacity = 64)
    override val events: Flow<EngineEvent> = _events

    override var positionMs: Long = 0
    override var durationMs: Long = 0

    var playing = false
        private set
    var loaded: Pair<String, Long>? = null
        private set
    var loadCount = 0
        private set
    var stopped = false
        private set
    val seeks = mutableListOf<Long>()

    /** When set, the next [play] throws (as ExoPlayer does when called on the wrong thread). */
    var failNextPlay = false

    override fun load(uri: String, startMs: Long) {
        loaded = uri to startMs
        loadCount++
        positionMs = startMs
        stopped = false
    }

    override fun play() {
        if (failNextPlay) {
            failNextPlay = false
            throw IllegalStateException("play() failed")
        }
        setPlaying(true)
    }

    override fun pause() = setPlaying(false)

    override fun seekTo(ms: Long) {
        seeks += ms
        positionMs = ms
    }

    override fun stop() {
        stopped = true
        setPlaying(false)
    }

    fun emit(event: EngineEvent) {
        check(_events.tryEmit(event))
    }

    /** The video loaded from [uri] (by default the loaded one) played to its end. */
    fun emitEnded(uri: String = loadedUri()) = emit(EngineEvent.Ended(uri))

    /** The video loaded from [uri] (by default the loaded one) failed. */
    fun emitError(uri: String = loadedUri()) = emit(EngineEvent.Error(uri))

    /** The video loaded from [uri] (by default the loaded one) is really playing. */
    fun emitStarted(uri: String = loadedUri()) = emit(EngineEvent.Started(uri))

    private fun loadedUri(): String = checkNotNull(loaded) { "nothing loaded; pass a uri" }.first

    private fun setPlaying(value: Boolean) {
        if (playing == value) return
        playing = value
        emit(EngineEvent.PlayingChanged(value))
    }
}

class FakeDevice(volume: Int = 5, override val volumeMax: Int = 15) : DeviceControls {
    private val _volumeChanges = MutableSharedFlow<Int>(extraBufferCapacity = 64)
    override val volumeChanges: Flow<Int> = _volumeChanges

    override var volume: Int = volume
        private set

    /** Every value passed to [setVolume], in order. */
    val volumeSets = mutableListOf<Int>()

    override fun setVolume(v: Int) {
        volumeSets += v
        volume = v
    }

    /** A change made outside the app, e.g. with the hardware buttons. */
    fun emitVolume(v: Int) {
        volume = v
        check(_volumeChanges.tryEmit(v))
    }
}

/** A battery whose every status comes from [emit]. */
class FakeBattery : Battery {
    private val _status = MutableSharedFlow<BatteryStatus>(extraBufferCapacity = 64)
    override val status: Flow<BatteryStatus> = _status

    fun emit(percent: Int?, charging: Boolean = false) {
        check(_status.tryEmit(BatteryStatus(percent, charging)))
    }
}

class FakeStore : StateStore {
    private val positions = mutableMapOf<String, Long>()

    /** When set, the next [setPosition] throws (as a failing disk would). */
    var failNextSetPosition = false

    override fun position(id: String): Long = positions[id] ?: 0L
    override fun setPosition(id: String, ms: Long) {
        if (failNextSetPosition) {
            failNextSetPosition = false
            throw IOException("disk full")
        }
        positions[id] = ms
    }
    override fun positions(): Map<String, Long> = positions.toMap()

    override var lastVideoId: String? = null
    /** How many times [locked] and [pin] were written. */
    var lockedWrites = 0
        private set
    var pinWrites = 0
        private set

    override var locked: Boolean = false
        set(value) {
            field = value
            lockedWrites++
        }
    override var pin: String? = null
        set(value) {
            field = value
            pinWrites++
        }
    override var useBackCamera: Boolean = false
    override var night: Boolean = false
    override var sideInsetDp: Int = 96
    override var brightness: Int = BRIGHTNESS_MAX
    override var setupCompletedOnce: Boolean = false

    override var saveBattery: Boolean = true
    override var remotes: List<PairedRemote> = emptyList()
    override val playerId: String = "a1b2c3d4e5f60718"
}

/** A camera that records what it was asked; [emitFrame] and [fail] act as the real feed would. */
class FakeCamera : CameraFeed {
    private val _frames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val frames: SharedFlow<ByteArray> = _frames
    private val _failures = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val failures: Flow<Unit> = _failures

    /** True between a successful [start] and [stop] (or [fail]). */
    @Volatile var running = false
        private set
    @Volatile var starts = 0
        private set
    @Volatile var stops = 0
        private set
    /** The `useBackCamera` of the last successful [start]. */
    @Volatile var backCamera: Boolean? = null
        private set

    /** When set, the next [start] throws, as the real feed does without the camera permission. */
    @Volatile var failNextStart = false

    /** Collectors of [frames] right now: the `/v3/camera` sockets that are listening. */
    val frameCollectors: Int get() = _frames.subscriptionCount.value

    /** When set, the next [start] throws it: a failure the feed did not expect (a bug, a CameraX surprise). */
    @Volatile var nextStartError: Exception? = null

    /** The night setting now; null while stopped. */
    @Volatile var night: Boolean? = null
        private set

    /** Whether each camera can do night: the front one, the back one. */
    var frontNight = true
    var backNight = true

    override fun nightAvailable(useBackCamera: Boolean): Boolean = if (useBackCamera) backNight else frontNight

    override fun setNight(on: Boolean) {
        check(running) { "setNight while stopped" }
        night = on
    }

    override fun start(useBackCamera: Boolean, night: Boolean) {
        nextStartError?.let {
            nextStartError = null
            throw it
        }
        if (failNextStart) {
            failNextStart = false
            throw SecurityException("no camera permission")
        }
        starts++
        running = true
        backCamera = useBackCamera
        this.night = night
    }

    override fun stop() {
        stops++
        running = false
    }

    fun emitFrame(bytes: ByteArray) {
        check(_frames.tryEmit(bytes))
    }

    /** The feed stopped by itself (the camera was taken by another app). */
    fun fail() {
        running = false
        check(_failures.tryEmit(Unit))
    }
}

/** A microphone that hears what [emit] says; [listeners] is how many sockets listen right now. */
class FakeSound : SoundFeed {
    private val _chunks = MutableSharedFlow<ByteArray>(extraBufferCapacity = 25, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val chunks: Flow<ByteArray> = _chunks
    val listeners: Int get() = _chunks.subscriptionCount.value

    fun emit(chunk: ByteArray) {
        check(_chunks.tryEmit(chunk))
    }
}

class FakeSource(var files: List<VideoFile> = listOf(video("a"), video("b"), video("c"))) : VideoSource {
    /** The scan cannot be done, as when the phone's media database does not answer. */
    var fails = false

    override suspend fun scan(): List<VideoFile> = if (fails) throw IOException("no answer") else files
}

/** A 60 s video with id [id], title [id] and uri "[id]-uri" in [section] ("" is the Movies root). */
fun video(id: String, section: String = "", durationMs: Long = 60_000, playable: Boolean = true) = VideoFile(
    id = id,
    uri = "$id-uri",
    relativePath = if (section.isEmpty()) "Movies/" else "Movies/$section/",
    displayName = "$id.mp4",
    durationMs = durationMs,
    playable = playable,
)
