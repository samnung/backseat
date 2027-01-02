package app.backseat.child.core

import app.backseat.child.camera.CameraFeed
import app.backseat.child.camera.CameraWatchers
import app.backseat.child.library.LibraryBuilder
import app.backseat.child.library.VideoFile
import app.backseat.child.library.VideoSource
import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * The single owner of all player state.
 *
 * Commands, engine events, outside volume changes, position ticks and new scan results all go
 * into one queue, and one coroutine in [scope] applies them strictly in arrival order. That
 * coroutine is the only place where state changes, so nothing can interleave with a command.
 *
 * While locked, commands from [Source.Touch] are ignored and outside volume changes are undone;
 * remotes and playback work as usual. The PIN calls go through the same queue.
 *
 * With no PIN set the phone cannot be locked at all, so it is never locked with no way to unlock it
 * on the device: no PIN matches, `SetLock(true)` and `SetSleep(true)` are ignored, and a saved lock
 * is dropped at start.
 *
 * Sleep pauses, blacks the screen out (a remote can light it up again, see [sleepLight]), locks and
 * turns the camera on; the brightness and lock from before are kept here only (not in the store), and
 * restored when Sleep ends: by `SetSleep(false)`, by a remote command that plays or stops, or by the
 * right PIN on the phone (which also unlocks). While sleeping, nothing starts playing unless a remote
 * asks. The screen going off pauses too, and coming back on plays again if the phone is locked. The camera is turned on
 * and off only here; [cameraWatchers] turns it off through the queue when nobody has watched for a while.
 *
 * A parent can limit the episodes. Every one that starts uses one up, by itself or by a child's tap, but not
 * one started from a remote. After the last one a note covers the screen and the phone is locked
 * ([PlayerState.episodesOver]) until a remote goes on or the PIN is entered. Like Sleep, only with a PIN;
 * the count is not kept over a restart, the lock is.
 *
 * The battery's level and charging come from [battery] through the same queue, and only go into the state.
 */
class CarController(
    private val engine: PlayerEngine,
    private val device: DeviceControls,
    private val store: StateStore,
    private val source: VideoSource,
    private val camera: CameraFeed,
    private val scope: CoroutineScope,
    /** Receives anything an engine, device or store call throws; the controller carries on. */
    private val onError: (Throwable) -> Unit = {},
    cameraIdleMs: Long = CameraWatchers.IDLE_MS,
    /** The phone's battery; unknown (and never reported) without one. */
    private val battery: Battery = Battery.Unknown,
    /** Whether remotes can copy the videos from this player. */
    filesAvailable: Boolean = false,
    /** Whether remotes can put videos on this player. */
    takesFiles: Boolean = false,
    /** Whether remotes can have shows fetched from a NAS. */
    fetchesFromNas: Boolean = false,
) {
    /** The `/v3/camera` sockets join and leave here; nobody watching for [cameraIdleMs] turns the camera off. */
    val cameraWatchers = CameraWatchers(scope, cameraIdleMs, onWatched = { inbox.trySend(Input.Watched(it)) }) {
        handle(Command.SetCamera(false), Source.Remote)
    }

    private val _state = MutableStateFlow(
        PlayerState(
            volume = device.volume,
            volumeMax = device.volumeMax,
            filesAvailable = filesAvailable,
            takesFiles = takesFiles,
            fetchesFromNas = fetchesFromNas,
            limitsEpisodes = true,
            brightness = store.brightness.coerceIn(0, BRIGHTNESS_MAX),
            locked = startsLocked(),
            night = store.night,
            nightAvailable = camera.nightAvailable(store.useBackCamera),
        ),
    )
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _sleepLight = MutableStateFlow(0)
    /**
     * How strongly the screen should shine during Sleep, 0 (black) to [BRIGHTNESS_MAX], so the camera
     * sees the child: the level a remote set, but only while somebody is looking at the picture.
     */
    val sleepLight: StateFlow<Int> = _sleepLight.asStateFlow()

    private val _wakeRequests = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /**
     * One item for each `Play`, `TogglePlay` and `PlayVideo`, for each `Next` and `Previous` with the
     * screen off, and for each remote command that ends Sleep or lights it up during Sleep: the screen
     * should turn on.
     */
    val wakeRequests: SharedFlow<Unit> = _wakeRequests.asSharedFlow()

    /** Everything that can change state. Only [process] consumes these. */
    private sealed interface Input {
        data class Cmd(val command: Command, val from: Source) : Input
        data class Engine(val event: EngineEvent) : Input
        data class VolumeChanged(val volume: Int) : Input
        data class BatteryChanged(val status: BatteryStatus) : Input
        data object Tick : Input
        data class Scanned(val files: List<VideoFile>, val applied: CompletableDeferred<Unit>) : Input
        data class Pin(val request: PinRequest, val pin: String, val answer: CompletableDeferred<Boolean>) : Input
        data class ScreenChanged(val on: Boolean) : Input
        data object RemoteConnected : Input
        data class Watched(val watched: Boolean) : Input
        data object CameraFailed : Input
        data class SoundAvailable(val available: Boolean) : Input
    }

    private enum class PinRequest { Unlock, Check, Set }

    private val inbox = Channel<Input>(Channel.UNLIMITED)

    /** Replaced as a whole, so [library] and [fileOf] can read it from any thread. */
    @Volatile private var catalog = Catalog(emptyList())

    /**
     * Videos the engine failed on, for this process only: a hiccup that is not the file's fault (storage
     * briefly gone, a decoder or audio failure, a file still being copied) must not grey a video out
     * for good. Replaced as a whole, so [library] can read it from any thread.
     */
    @Volatile private var unplayable: Set<String> = emptySet()

    // Owned by the processing coroutine.
    /** The uri passed to the engine for the loaded video; engine events for any other uri are stale. */
    private var loadedUri: String? = null
    private var ticker: Job? = null
    private var ticksSinceSave = 0
    /** What we last asked the engine for; [PlayerState.playing] is what the engine reports. */
    private var playRequested = false
    private var screenOn = true
    /** The screen going off paused the loaded video, and no command has played, paused or left it since. */
    private var pausedByScreen = false
    /** With a limit: the episode that counts now, also after it was left for the library; null when the next to start does. */
    private var counted: String? = null
    /** While the note is up: what Play goes on with, and the lock to go back to. */
    private var upNext: String? = null
    private var lockedBeforeNote = false
    /** While sleeping: what to restore when Sleep ends. Null while awake. */
    private var beforeSleep: BeforeSleep? = null
    /** Somebody is looking at the camera picture, or was a moment ago. */
    private var watched = false
    /**
     * The loaded video was reached by moving on from a failed one, and nothing has really played since.
     * Another failure now is the second in a row: it ends on the library and marks nothing.
     */
    private var advancedAfterError = false

    private data class BeforeSleep(val brightness: Int, val locked: Boolean)

    private val processor: Job

    init {
        // Subscribe before anything can be emitted, so no engine event is missed.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            engine.events.collect { inbox.trySend(Input.Engine(it)) }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            device.volumeChanges.collect { inbox.trySend(Input.VolumeChanged(it)) }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Only something to show: a battery that fails leaves the level unknown, and the player plays on.
            reportingErrors { battery.status.collect { inbox.trySend(Input.BatteryChanged(it)) } }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            camera.failures.collect { inbox.trySend(Input.CameraFailed) }
        }
        processor = scope.launch {
            try {
                for (input in inbox) reportingErrors { process(input) }
            } finally {
                inbox.close()
                reportingErrors { savePosition() } // the controller is going away: keep the last few seconds
            }
        }
    }

    /** Queues [command]; never blocks and never throws. */
    fun handle(command: Command, from: Source = Source.Remote) {
        inbox.trySend(Input.Cmd(command, from))
    }

    /**
     * Rescans and returns once the result is in effect; bumps `libraryRevision` when it differs. False when the
     * videos cannot be read: the library stays as it was, as an empty one would take the thumbnails with it.
     */
    suspend fun refreshLibrary(): Boolean {
        val files = try {
            source.scan()
        } catch (e: IOException) {
            onError(e)
            return false
        }
        // A child of the processor, so it is cancelled (and this call ends) if the processor is gone.
        val applied = CompletableDeferred<Unit>(parent = processor)
        inbox.trySend(Input.Scanned(files, applied))
        applied.await()
        return true
    }

    fun library(): LibraryResponse {
        // State is published after the set is replaced, so the revision read here is never newer
        // than the unplayable set read with it.
        val revision = _state.value.libraryRevision
        return LibraryBuilder.build(catalog.files, store.positions(), unplayable, store.lastVideoId, revision)
    }

    fun fileOf(videoId: String): VideoFile? = catalog.byId[videoId]

    /** A remote opened `/v3/control`. While sleeping it gets the camera picture back, if it went off. */
    fun onRemoteConnected() {
        inbox.trySend(Input.RemoteConnected)
    }

    /** Whether the microphone may be used now; remotes offer Sound only then. */
    fun onSoundAvailable(available: Boolean) {
        inbox.trySend(Input.SoundAvailable(available))
    }

    /** The phone's screen turned on or off, whoever did it. */
    fun onScreenChanged(on: Boolean) {
        inbox.trySend(Input.ScreenChanged(on))
    }

    /**
     * True when [pin] is the PIN, and then unlocks, leaving Sleep too: whoever typed it wants the phone
     * back. When neither locked nor sleeping it only checks, like [checkPin].
     * Like every PIN call it is applied after everything queued before it, and returns once applied.
     */
    suspend fun unlockWithPin(pin: String): Boolean = ask(PinRequest.Unlock, pin)

    /** True when [pin] is the PIN set with [setPin]; always false while none is set. */
    suspend fun checkPin(pin: String): Boolean = ask(PinRequest.Check, pin)

    /**
     * Sets the PIN, whether or not one is set (the screens ask for the current one first). False, and
     * nothing changes, unless [isAcceptablePin].
     */
    suspend fun setPin(pin: String): Boolean = ask(PinRequest.Set, pin)

    /** A saved lock counts only when there is a PIN to undo it with; otherwise it is cleared. */
    private fun startsLocked(): Boolean {
        if (!store.locked) return false
        if (store.pin != null) return true
        store.locked = false
        return false
    }

    private suspend fun ask(request: PinRequest, pin: String): Boolean {
        // A child of the processor, so it is cancelled (and this call ends) if the processor is gone.
        val answer = CompletableDeferred<Boolean>(parent = processor)
        inbox.trySend(Input.Pin(request, pin, answer))
        return answer.await()
    }

    // ---------------------------------------------------------------------------------------------
    // Everything below runs only in the processing coroutine.

    private fun process(input: Input) {
        when (input) {
            is Input.Cmd -> if (accepts(input.command, input.from)) applyCommand(input.command, input.from)
            is Input.Engine -> onEngineEvent(input.event)
            is Input.VolumeChanged -> onOutsideVolume(input.volume)
            is Input.BatteryChanged -> update { copy(batteryPercent = input.status.percent, charging = input.status.charging) }
            Input.Tick -> onTick()
            is Input.Scanned ->
                try {
                    onScanned(input.files)
                } finally {
                    input.applied.complete(Unit) // never leave refreshLibrary() waiting
                }
            is Input.Pin -> {
                var answer = false
                try {
                    answer = answerPin(input.request, input.pin)
                } finally {
                    input.answer.complete(answer) // never leave a PIN call waiting
                }
            }
            is Input.ScreenChanged -> onScreen(input.on)
            Input.RemoteConnected -> if (beforeSleep != null) setCamera(true)
            is Input.Watched -> {
                watched = input.watched
                refreshSleepLight()
            }
            Input.CameraFailed -> if (_state.value.cameraOn) setCamera(false)
            is Input.SoundAvailable -> update { copy(soundAvailable = input.available) }
        }
    }

    /** Runs [block]; an exception (other than cancellation) goes to [onError] instead of ending the processor. */
    private inline fun reportingErrors(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
        }
    }

    private fun applyCommand(command: Command, from: Source) {
        // Leaving Sleep by a remote command lights the screen, whatever the command does next: it may
        // have timed out meanwhile. One request per command, also for those that ask anyway.
        val leaving = beforeSleep != null && leavesSleep(command)
        if (leaving) leaveSleep()
        val goingOn = _state.value.episodesOver && endsTheNote(command)
        if (leaving || goingOn || asksForTheScreen(command)) wake()
        if (goingOn) return goOnAfterTheNote(command)
        val byParent = from == Source.Remote
        when (command) {
            Command.Play -> play(byParent)
            Command.TogglePlay -> if (loaded != null && playRequested) pause() else play(byParent)
            Command.Pause -> pause()
            Command.Stop -> stop()
            Command.Next -> next(byParent)
            Command.Previous -> previous(byParent)
            is Command.SeekTo -> seekTo(command.positionMs)
            is Command.SeekBy -> if (loaded != null) seekTo(engine.positionMs + command.deltaMs)
            is Command.PlayVideo -> switchTo(command.videoId, byParent)
            is Command.VolumeStep -> {
                val volume = (device.volume + command.delta).coerceIn(0, device.volumeMax)
                device.setVolume(volume)
                update { copy(volume = volume) }
            }
            is Command.BrightnessStep -> {
                val brightness = (_state.value.brightness + command.delta).coerceIn(0, BRIGHTNESS_MAX)
                if (beforeSleep == null) store.brightness = brightness // a parent's choice; Sleep's light is not kept
                update { copy(brightness = brightness) }
                val lit = _sleepLight.value > 0
                refreshSleepLight()
                // More light asked for, and the screen may have gone off since it was lit.
                if (lit && command.delta > 0 && _sleepLight.value > 0) wake()
            }
            is Command.SetLock -> setLocked(command.locked)
            is Command.SetSleep -> if (command.sleeping) sleep() else leaveSleep()
            is Command.SetCamera -> setCamera(command.on)
            is Command.SetNight -> setNight(command.on)
            is Command.SetEpisodeLimit -> if (byParent) setEpisodeLimit(command.episodes)
        }
    }

    // --- Lock ---

    /**
     * Remotes may do anything. The child's screen has no lock control, and is ignored while locked or
     * sleeping.
     */
    private fun accepts(command: Command, from: Source): Boolean = when (from) {
        Source.Remote -> true
        Source.Touch -> !_state.value.locked && beforeSleep == null && command !is Command.SetLock
    }

    /** While sleeping the screen stays locked; the lock set here is the one Sleep ends with. */
    private fun setLocked(locked: Boolean) {
        val asleep = beforeSleep
        if ((asleep?.locked ?: _state.value.locked) == locked) return
        if (locked && store.pin == null) return // nothing could unlock it on the phone
        store.locked = locked
        if (asleep != null) beforeSleep = asleep.copy(locked = locked) else update { copy(locked = locked) }
    }

    /**
     * Follows a volume change made outside the app; while locked, sets the volume back instead. Setting
     * it back is reported here again, equal to the state's volume, so it is not undone a second time.
     */
    private fun onOutsideVolume(volume: Int) {
        val current = _state.value
        when {
            !current.locked -> update { copy(volume = volume) }
            volume != current.volume -> device.setVolume(current.volume)
        }
    }

    private fun answerPin(request: PinRequest, pin: String): Boolean = when (request) {
        PinRequest.Check -> pinMatches(store.pin, pin)
        PinRequest.Unlock -> pinMatches(store.pin, pin).also {
            if (it) {
                leaveSleep()
                leaveTheNote(locked = false)
                setLocked(false)
            }
        }
        PinRequest.Set -> isAcceptablePin(pin).also { if (it) store.pin = pin }
    }

    // --- Screen ---

    /**
     * Nothing plays to a dark screen: going off pauses. Coming back on plays again only while locked,
     * when the child could not press play; unlocked, the video waits for whoever has the phone.
     */
    private fun onScreen(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        if (!on) {
            if (!playRequested) return
            pause()
            pausedByScreen = true
        } else if (pausedByScreen) {
            pausedByScreen = false
            if (_state.value.locked) play(byParent = false)
        }
    }

    // --- Episodes ---

    /** Counts from here: the episode that is loaded is the first of them. */
    private fun setEpisodeLimit(episodes: Int?) {
        if (episodes != null && (episodes < 1 || store.pin == null)) return // nothing could end the note on the phone
        counted = loaded
        update { copy(episodesLeft = episodes) }
    }

    /**
     * Whether [id] may start, using up an episode if it is another one than the one that counts now. What
     * a parent starts takes that one's place and uses nothing. When there is none left, this is the end.
     */
    private fun mayStart(id: String, byParent: Boolean): Boolean {
        val left = _state.value.episodesLeft ?: return true
        if (!byParent && counted != null && counted != id) {
            if (left <= 1) {
                savePosition()
                endEpisodes(upNext = id)
                return false
            }
            update { copy(episodesLeft = left - 1) }
        }
        counted = id
        return true
    }

    /** The episode [id] played to its end. True when it was the last one, and the note is up. */
    private fun episodeEnded(id: String): Boolean {
        val left = _state.value.episodesLeft ?: return false
        if (left <= 1) {
            endEpisodes(upNext = neighbour(id, step = 1))
            return true
        }
        counted = null
        update { copy(episodesLeft = left - 1) }
        return false
    }

    /** The note, and the lock with it: published together, so no tap gets in between. [upNext] is what Play goes on with. */
    private fun endEpisodes(upNext: String?) {
        lockedBeforeNote = beforeSleep?.locked ?: _state.value.locked
        this.upNext = upNext
        counted = null
        store.locked = true
        beforeSleep = beforeSleep?.copy(locked = true)
        update { copy(episodesOver = true, episodesLeft = null, locked = true) }
        stopOnLibrary()
    }

    /** Takes the note away, if it is up; the lock is then as before it, or as [locked] says. */
    private fun leaveTheNote(locked: Boolean = lockedBeforeNote) {
        if (!_state.value.episodesOver) return
        update { copy(episodesOver = false) }
        setLocked(locked)
    }

    private fun endsTheNote(command: Command): Boolean = when (command) {
        Command.Play, Command.TogglePlay, Command.Next, Command.Previous, Command.Stop -> true
        is Command.PlayVideo -> isPlayable(command.videoId)
        is Command.SetLock -> !command.locked
        else -> false
    }

    /** A parent's command while the note is up (nobody else gets here: the phone is locked). */
    private fun goOnAfterTheNote(command: Command) {
        leaveTheNote(locked = if (command is Command.SetLock) false else lockedBeforeNote)
        when (command) {
            Command.Play, Command.TogglePlay, Command.Next -> upNext ?: store.lastVideoId
            Command.Previous -> store.lastVideoId
            is Command.PlayVideo -> command.videoId
            else -> null
        }?.let { switchTo(it, byParent = true) }
    }

    // --- Sleep ---

    /** Commands from a remote that end Sleep before they act: they play, or leave the video, or end Sleep itself. */
    private fun leavesSleep(command: Command): Boolean = when (command) {
        Command.Play, Command.TogglePlay, is Command.PlayVideo, Command.Stop, Command.Next, Command.Previous -> true
        is Command.SetSleep -> !command.sleeping
        else -> false
    }

    /**
     * Commands that ask for the screen even while awake: they start playback. Next and Previous do too
     * when they find the screen off; with it on there is nothing to ask for.
     */
    private fun asksForTheScreen(command: Command): Boolean = when (command) {
        Command.Play, Command.TogglePlay, is Command.PlayVideo -> true
        Command.Next, Command.Previous -> !screenOn && loaded != null
        else -> false
    }

    /** Puts the brightness and lock aside, then black, locked, camera on, paused. Needs a PIN, as a lock does. */
    private fun sleep() {
        if (beforeSleep != null || store.pin == null) return
        val now = _state.value
        beforeSleep = BeforeSleep(now.brightness, now.locked)
        update { copy(sleeping = true, locked = true, brightness = 0) } // black until a remote asks for light
        setCamera(true)
        pause()
    }

    /** Restores the brightness and lock from before Sleep and turns the camera off; the video stays as it is. */
    private fun leaveSleep() {
        val asleep = beforeSleep ?: return
        beforeSleep = null
        update { copy(sleeping = false, locked = asleep.locked, brightness = asleep.brightness) }
        refreshSleepLight()
        setCamera(false)
    }

    /** Works out [sleepLight] again after anything it depends on changed; lighting up turns the screen on. */
    private fun refreshSleepLight() {
        val now = _state.value
        val light = if (beforeSleep != null && watched && now.cameraOn) now.brightness else 0
        val before = _sleepLight.value
        _sleepLight.value = light
        if (before == 0 && light > 0) wake()
    }

    // --- Camera ---

    /**
     * Starts or stops the feed. A feed that cannot start leaves the camera off and never stops what the
     * caller is doing (Sleep still pauses and locks). Without the permission the feed has logged why;
     * anything else it throws is unexpected and goes to [onError], once, and the feed is stopped.
     */
    private fun setCamera(on: Boolean) {
        if (_state.value.cameraOn == on) return
        if (on) {
            val back = store.useBackCamera
            try {
                camera.start(back, _state.value.night)
            } catch (e: SecurityException) {
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e)
                reportingErrors { camera.stop() }
                return
            }
            update { copy(cameraOn = true, nightAvailable = camera.nightAvailable(back)) }
            cameraWatchers.cameraStarted()
        } else {
            cameraWatchers.cameraStopped()
            update { copy(cameraOn = false) }
            camera.stop() // after a failure too, so the feed and the state agree whatever came first
        }
        refreshSleepLight()
    }

    private fun setNight(on: Boolean) {
        if (_state.value.night == on) return
        store.night = on
        update { copy(night = on) }
        if (_state.value.cameraOn) camera.setNight(on)
    }

    private fun onEngineEvent(event: EngineEvent) {
        when (event) {
            is EngineEvent.PlayingChanged -> {
                playRequested = event.playing
                if (event.playing) {
                    startTicker()
                } else {
                    stopTicker()
                    savePosition()
                }
                update { copy(playing = event.playing, positionMs = currentPosition()) }
            }
            is EngineEvent.Ended -> {
                val finished = loadedFrom(event.uri) ?: return
                store.setPosition(finished, 0)
                if (!episodeEnded(finished)) advance(saveCurrent = false, byParent = false)
            }
            is EngineEvent.Started -> if (loadedFrom(event.uri) != null) advancedAfterError = false
            is EngineEvent.Error -> {
                val broken = loadedFrom(event.uri) ?: return
                if (advancedAfterError) {
                    // Two in a row with nothing played between: probably not the files. Stop here
                    // rather than grey out the rest of the section one by one.
                    counted = null
                    stopOnLibrary()
                    return
                }
                unplayable = unplayable + broken
                update { copy(libraryRevision = libraryRevision + 1) }
                counted = null // it used nothing up: the next one takes its place
                advance(saveCurrent = false, byParent = false)
                advancedAfterError = loaded != null
            }
        }
    }

    private fun onTick() {
        if (loaded == null || !_state.value.playing) return // a tick queued before the ticker stopped
        if (++ticksSinceSave >= SAVE_EVERY_TICKS) {
            ticksSinceSave = 0
            savePosition()
        }
        update { copy(positionMs = engine.positionMs, durationMs = currentDuration()) }
    }

    private fun onScanned(files: List<VideoFile>) {
        val next = Catalog(files)
        if (next.byId == catalog.byId) return
        catalog = next
        update { copy(libraryRevision = libraryRevision + 1) }
    }

    // --- Playback ---

    private val loaded: String? get() = _state.value.videoId

    /** The loaded video's id if it was loaded from [uri]; null for an event about a video already replaced. */
    private fun loadedFrom(uri: String): String? = loaded?.takeIf { uri == loadedUri }

    private fun play(byParent: Boolean) {
        if (loaded == null) {
            store.lastVideoId?.let { switchTo(it, byParent) }
            return
        }
        pausedByScreen = false
        playRequested = true
        engine.play()
    }

    private fun pause() {
        if (loaded == null) return
        savePosition()
        pausedByScreen = false
        playRequested = false
        engine.pause()
        update { copy(positionMs = engine.positionMs) }
    }

    /** Back to the library; `lastVideoId` is kept, so the video shows under Continue and `Play` resumes it. */
    private fun stop() {
        if (loaded == null) return
        savePosition()
        stopOnLibrary()
    }

    private fun seekTo(ms: Long) {
        if (loaded == null) return
        val target = ms.coerceIn(0, currentDuration())
        engine.seekTo(target)
        update { copy(positionMs = target, durationMs = currentDuration()) }
    }

    private fun previous(byParent: Boolean) {
        val current = loaded ?: return
        val previous = neighbour(current, step = -1)
        if (engine.positionMs > RESTART_THRESHOLD_MS || previous == null) seekTo(0) else switchTo(previous, byParent)
    }

    private fun next(byParent: Boolean) = advance(saveCurrent = true, byParent)

    /**
     * Moves on to the next playable video in the section, or stops on the library. While sleeping
     * (only an engine event gets here then) the next video is loaded but not played.
     */
    private fun advance(saveCurrent: Boolean, byParent: Boolean) {
        val current = loaded ?: return
        if (saveCurrent) savePosition()
        val next = neighbour(current, step = 1)
        if (next == null) stopOnLibrary() else if (mayStart(next, byParent)) load(next, play = beforeSleep == null)
    }

    /** Saves the current video's position and plays [id], if it can be played. */
    private fun switchTo(id: String, byParent: Boolean) {
        if (!isPlayable(id) || !mayStart(id, byParent)) return
        savePosition()
        load(id)
    }

    /**
     * Loads [id] at its saved position and plays it if [play], else leaves it paused (the engine may
     * keep playing across items otherwise). The caller has checked it is playable.
     */
    private fun load(id: String, play: Boolean = true) {
        advancedAfterError = false
        val file = catalog.byId.getValue(id)
        val saved = store.position(id)
        val nearEnd = file.durationMs > 0 && file.durationMs - saved <= NEAR_END_MS
        val start = if (nearEnd || saved < 0) 0 else saved
        engine.load(file.uri, start)
        // Record what the engine now holds before anything else can throw, so `videoId` and
        // `loadedUri` always describe the same video.
        loadedUri = file.uri
        update {
            copy(
                videoId = id,
                title = LibraryBuilder.title(file.displayName),
                positionMs = start,
                durationMs = file.durationMs,
            )
        }
        pausedByScreen = false
        playRequested = play
        if (play) engine.play() else engine.pause()
        store.lastVideoId = id
    }

    private fun stopOnLibrary() {
        advancedAfterError = false
        stopTicker()
        pausedByScreen = false
        playRequested = false
        loadedUri = null
        update { copy(videoId = null, title = null, positionMs = 0, durationMs = 0) }
        engine.stop()
    }

    private fun savePosition() {
        val id = loaded ?: return
        store.setPosition(id, engine.positionMs)
    }

    // --- Ticker ---

    private fun startTicker() {
        if (ticker != null) return
        ticksSinceSave = 0
        ticker = scope.launch {
            while (true) {
                delay(TICK_MS)
                inbox.trySend(Input.Tick)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    // --- Library lookups ---

    private fun isPlayable(id: String): Boolean {
        val file = catalog.byId[id] ?: return false
        return file.playable && file.uri.isNotBlank() && id !in unplayable
    }

    /** The nearest playable video [step] places away in [id]'s section, in library order. */
    private fun neighbour(id: String, step: Int): String? {
        val order = catalog.sectionOrder[id] ?: return null
        var i = order.indexOf(id) + step
        while (i in order.indices) {
            if (isPlayable(order[i])) return order[i]
            i += step
        }
        return null
    }

    private fun currentPosition(): Long = if (loaded == null) 0 else engine.positionMs

    private fun currentDuration(): Long {
        val fromEngine = engine.durationMs
        if (fromEngine > 0) return fromEngine
        return loaded?.let { catalog.byId[it]?.durationMs } ?: 0
    }

    private inline fun update(change: PlayerState.() -> PlayerState) {
        _state.value = _state.value.change()
    }

    private fun wake() {
        _wakeRequests.tryEmit(Unit)
    }

    private companion object {
        const val TICK_MS = 1_000L
        const val SAVE_EVERY_TICKS = 5
        const val RESTART_THRESHOLD_MS = 3_000L
        const val NEAR_END_MS = 10_000L
    }
}
