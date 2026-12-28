package app.backseat.child.power

import app.backseat.child.pairing.PairingMode
import app.backseat.protocol.NasStatus
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Decides when the phone must stay awake and when it may sleep: it stays awake while something goes on
 * ([now]) and for [linger] after that, or after a [touch]. While Sleep is on it stays awake for
 * [sleepLimit] after the last thing that went on, so that a Sleep nobody ends does not cost a night.
 *
 * [hold] takes (true) or lets go of (false) whatever keeps the phone awake, alternately, on the thread
 * the news came on: a phone just woken by a connection may be asleep again before another thread runs.
 * [clock] is monotonic ms and counts while the phone sleeps. The timer in [scope] does not, but it only
 * matters while the phone is held awake. Safe from any thread.
 */
class StayAwake(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val linger: Duration = 10.minutes,
    private val sleepLimit: Duration = 4.hours,
    private val hold: (Boolean) -> Unit,
) {
    private var busy = false
    private var atWork = false
    private var sleeping = false
    private var held = false
    private var closed = false

    /** When something last went on; and the same for Sleep, where only being busy counts. */
    private var quietSince = clock()
    private var sleepSince = quietSince
    private var timer: Job? = null

    init {
        settle()
    }

    /** Somebody has just asked the player for something, whoever it was. */
    @Synchronized
    fun touch() {
        quietSince = clock()
        settle()
    }

    /**
     * What goes on from now on. [atWork]: the player sees to something by itself. That keeps the phone awake
     * too, but does not make Sleep last longer: it comes back every few hours, all night.
     */
    @Synchronized
    fun now(busy: Boolean, sleeping: Boolean, atWork: Boolean = false) {
        val time = clock()
        if (this.busy || this.atWork) quietSince = time
        if (this.busy || !this.sleeping) sleepSince = time
        this.busy = busy
        this.atWork = atWork
        this.sleeping = sleeping
        settle()
    }

    @Synchronized
    fun close() {
        closed = true
        settle()
    }

    private fun settle() {
        timer?.cancel()
        timer = null
        val left = when {
            busy || atWork -> Duration.INFINITE
            sleeping -> maxOf(leftOf(quietSince, linger), leftOf(sleepSince, sleepLimit))
            else -> leftOf(quietSince, linger)
        }
        val needed = !closed && left > Duration.ZERO
        if (needed != held) {
            held = needed
            hold(needed)
        }
        if (needed && left.isFinite()) {
            timer = scope.launch {
                delay(left)
                timeIsUp()
            }
        }
    }

    @Synchronized
    private fun timeIsUp() = settle()

    private fun leftOf(since: Long, time: Duration) = time - (clock() - since).milliseconds
}

/**
 * Whether anything goes on that needs the phone awake. The camera and the microphone are not among it: they
 * only run for a remote that is connected.
 */
fun busy(
    /** The parent's switch: without it the phone is always kept awake. */
    saveBattery: Flow<Boolean>,
    screenOn: Flow<Boolean>,
    player: Flow<PlayerState>,
    /** Paired remotes connected over Wi-Fi, and over Bluetooth. */
    wifi: Flow<Int>,
    bluetooth: Flow<Int>,
    pairing: Flow<PairingMode>,
): Flow<Boolean> = combine(
    listOf(
        saveBattery.map { !it },
        screenOn,
        player.map { it.playing || it.charging },
        wifi.map { it > 0 },
        bluetooth.map { it > 0 },
        pairing.map { it is PairingMode.Open },
    ),
) { reasons -> reasons.any { it } }

val NasStatus.keepsAwake: Boolean get() = looking || fetching != null
