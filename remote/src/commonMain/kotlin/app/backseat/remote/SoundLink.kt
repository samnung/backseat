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

    /** On, but this phone's volume is all the way down: neither the car nor the beep can be heard. */
    Muted,

    /** On, but nothing has been heard for so long that this phone beeps. */
    Lost,
}

/**
 * This phone's speaker. Called on the view model's one thread; nothing here may block or throw. It
 * plays with the app away and the phone locked, beside other apps' sound.
 */
interface SoundOutput {
    /** Whether the phone's volume for this is all the way down. */
    val muted: Boolean

    fun start()

    /**
     * One piece of sound, in the protocol's `SoundFormat`. True while the phone really plays what it is
     * given; false when it does not: during a phone call, say, or in the first moment. Each piece and each
     * beep is also a new try to get back a speaker that was lost.
     */
    fun play(chunk: ByteArray): Boolean

    /** One short beep, if the phone lets it be heard. */
    fun beep()

    fun stop()
}

/**
 * The sound of the car, on its own `/v3/audio` socket beside the control link, like [CameraLink]; it
 * changes nothing there either.
 *
 * When nothing has been heard for [alarmMs], whatever the reason, the phone beeps every [beepEveryMs]
 * until sound comes or this is turned off: silence must never be mistaken for a child sleeping
 * quietly. Heard is what this phone played, not what arrived. During a phone call it cannot beep
 * either, but the count goes on, so a speaker that is not given back afterwards ends in the beep too.
 * With the phone's volume all the way down nobody hears the beep either; that is [SoundStatus.Muted],
 * looked at every [volumeMs].
 */
internal class SoundLink(
    private val connector: Connector,
    private val output: SoundOutput,
    private val silenceMs: Long = 3_000,
    private val alarmMs: Long = 10_000,
    private val beepEveryMs: Long = 2_000,
    private val volumeMs: Long = 1_000,
) {
    private val _status = MutableStateFlow(SoundStatus.Off)
    val status: StateFlow<SoundStatus> = _status.asStateFlow()

    /** Listens to the car of [targets] until cancelled. Throws nothing but cancellation. */
    suspend fun listen(targets: Flow<WifiTarget?>) {
        output.start()
        var lost = false
        fun say() {
            _status.value = if (output.muted) SoundStatus.Muted else if (lost) SoundStatus.Lost else SoundStatus.On
        }
        try {
            coroutineScope {
                launch {
                    while (true) {
                        say()
                        delay(volumeMs)
                    }
                }
                var alarm: Job? = null
                fun heardNow() {
                    if (lost) {
                        lost = false
                        say()
                    }
                    alarm?.cancel()
                    alarm = launch {
                        delay(alarmMs)
                        lost = true
                        say()
                        while (true) {
                            output.beep()
                            delay(beepEveryMs)
                        }
                    }
                }
                heardNow()
                targets.distinctUntilChanged().collectLatest { target ->
                    if (target == null) return@collectLatest
                    keepOpen(silenceMs, open = { connector.audio(target.host, target.pairing) }) { chunk ->
                        if (output.play(chunk)) heardNow()
                    }
                }
            }
        } finally {
            output.stop()
            _status.value = SoundStatus.Off
        }
    }
}
