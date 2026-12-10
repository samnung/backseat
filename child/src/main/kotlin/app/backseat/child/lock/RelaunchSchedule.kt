package app.backseat.child.lock

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** First relaunch after the schedule starts. */
const val RELAUNCH_FIRST_MS = 300L

/** Then one relaunch this often, for [RELAUNCH_FAST_TRIES] tries in all... */
const val RELAUNCH_EVERY_MS = 700L

const val RELAUNCH_FAST_TRIES = 5

/** ...and after that one this often, for as long as it takes. */
const val RELAUNCH_SLOW_MS = 5_000L

/**
 * When to bring the activity back: it runs while the phone is locked, the activity is away (it lost
 * focus or stopped) and the screen is on, and only then. Each time those three become true together
 * it starts afresh: [RELAUNCH_FIRST_MS], then every [RELAUNCH_EVERY_MS] for [RELAUNCH_FAST_TRIES]
 * tries, then every [RELAUNCH_SLOW_MS]. [relaunch] does the starting. When the fast tries have not
 * brought the activity back, [onStillAway] is told, once each time the activity is away.
 *
 * Away while unlocked costs nothing: no timer runs. Every call must come from [scope]'s thread.
 */
class RelaunchSchedule(
    private val scope: CoroutineScope,
    private val locked: StateFlow<Boolean>,
    private val relaunch: () -> Unit,
    /** Receives the number of tries made when the fast tries are over and the activity is still away. */
    private val onStillAway: (tries: Int) -> Unit = {},
    /** Receives what [relaunch] throws; the schedule carries on. */
    private val onError: (Exception) -> Unit = {},
    screenOn: Boolean = true,
) {
    private var away = false
    private var screenOn = screenOn
    private var warnedWhileAway = false
    private var job: Job? = null

    init {
        // A lock that arrives while the activity is away starts the schedule; an unlock stops it.
        scope.launch { locked.collect { update() } }
    }

    /** The activity lost focus or stopped. Reported whether locked or not. */
    fun activityLeft() {
        if (away) return
        away = true
        warnedWhileAway = false
        update()
    }

    /** The activity is resumed and has focus. */
    fun activityBack() {
        away = false
        update()
    }

    /** The screen turned on or off: nothing is tried while it is off. */
    fun screenChanged(on: Boolean) {
        screenOn = on
        update()
    }

    private fun update() {
        if (!(locked.value && away && screenOn)) {
            job?.cancel()
            job = null
        } else if (job?.isActive != true) {
            job = scope.launch { run() }
        }
    }

    private suspend fun run() {
        delay(RELAUNCH_FIRST_MS)
        var tries = 0
        while (true) {
            tryRelaunch()
            tries++
            when {
                tries < RELAUNCH_FAST_TRIES -> delay(RELAUNCH_EVERY_MS)
                tries == RELAUNCH_FAST_TRIES -> {
                    delay(RELAUNCH_EVERY_MS) // the fast phase is over: still away
                    if (!warnedWhileAway) {
                        warnedWhileAway = true
                        onStillAway(tries)
                    }
                    delay(RELAUNCH_SLOW_MS - RELAUNCH_EVERY_MS)
                }
                else -> delay(RELAUNCH_SLOW_MS)
            }
        }
    }

    private fun tryRelaunch() {
        try {
            relaunch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
        }
    }
}
