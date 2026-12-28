package app.backseat.child.power

import app.backseat.protocol.NasStatus
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private var sleeping = false
    private var held = false
    private var closed = false

    /** When something last went on; and the same for Sleep, which a [touch] does not count for. */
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

    /** What goes on from now on. */
    @Synchronized
    fun now(busy: Boolean, sleeping: Boolean) {
        val time = clock()
        if (this.busy) quietSince = time
        if (this.busy || !this.sleeping) sleepSince = time
        this.busy = busy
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
        val left = if (busy) Duration.INFINITE else maxOf(leftOf(quietSince, linger), if (sleeping) leftOf(sleepSince, sleepLimit) else Duration.ZERO)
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

/** The player is doing something that a sleeping phone could not, or has power to spare. */
val PlayerState.keepsAwake: Boolean get() = playing || charging

val NasStatus.keepsAwake: Boolean get() = looking || fetching != null
