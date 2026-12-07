package app.carapp.child.core

import app.carapp.child.library.VideoFile
import app.carapp.child.library.VideoSource
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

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

class FakeStore : StateStore {
    private val positions = mutableMapOf<String, Long>()
    private val unplayable = mutableSetOf<String>()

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
    override var sideInsetDp: Int = 96

    override fun markUnplayable(id: String) {
        unplayable += id
    }
    override fun unplayable(): Set<String> = unplayable.toSet()
}

class FakeSource(var files: List<VideoFile> = listOf(video("a"), video("b"), video("c"))) : VideoSource {
    override suspend fun scan(): List<VideoFile> = files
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
