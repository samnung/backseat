package app.backseat.remote

import app.backseat.remote.net.Connector
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Sound from the car, as the parent turned it on or off. */
enum class SoundStatus {
    Off,
    On,

    /** On, but nothing has been heard for so long that this phone beeps. */
    Lost,
}

/**
 * This phone's speaker. Called on the view model's one thread; nothing here may block or throw. It
 * plays with the app away and the phone locked, beside other apps' sound.
 */
interface SoundOutput {
    /** A phone call (or the like) has taken the speaker. */
    val interrupted: StateFlow<Boolean>

    fun start()

    /** One piece of sound, in the protocol's `SoundFormat`. */
    fun play(chunk: ByteArray)

    /** One short beep. */
    fun beep()

    fun stop()
}

/**
 * The sound of the car, on its own `/v3/audio` socket beside the control link, like [CameraLink]; it
 * changes nothing there either.
 *
 * When nothing has been heard for [alarmMs], whatever the reason, the phone beeps every [beepEveryMs]
 * until sound comes or this is turned off: silence must never be mistaken for a child sleeping
 * quietly. During an interruption nothing plays, beeps or counts.
 */
internal class SoundLink(
    private val connector: Connector,
    private val output: SoundOutput,
    private val silenceMs: Long = 3_000,
    private val alarmMs: Long = 10_000,
    private val beepEveryMs: Long = 2_000,
) {
    private val _status = MutableStateFlow(SoundStatus.Off)
    val status: StateFlow<SoundStatus> = _status.asStateFlow()

    /** Listens to the car of [targets] until cancelled. Throws nothing but cancellation. */
    suspend fun listen(targets: Flow<WifiTarget?>) {
        output.start()
        _status.value = SoundStatus.On
        try {
            coroutineScope {
                var alarm: Job? = null
                fun heardNow() {
                    _status.value = SoundStatus.On
                    alarm?.cancel()
                    alarm = launch {
                        delay(alarmMs)
                        _status.value = SoundStatus.Lost
                        while (true) {
                            output.beep()
                            delay(beepEveryMs)
                        }
                    }
                }
                launch {
                    output.interrupted.collect { interrupted ->
                        heardNow()
                        if (interrupted) alarm?.cancel()
                    }
                }
                targets.distinctUntilChanged().collectLatest { target ->
                    if (target == null) return@collectLatest
                    keepOpen(silenceMs, open = { connector.audio(target.host, target.pairing) }) { chunk ->
                        if (output.interrupted.value) return@keepOpen
                        heardNow()
                        output.play(chunk)
                    }
                }
            }
        } finally {
            output.stop()
            _status.value = SoundStatus.Off
        }
    }
}
