package app.carapp.child.lock

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** First relaunch after the activity is left. */
const val RELAUNCH_FIRST_MS = 300L

/** Then one relaunch this often, until the activity is back. */
const val RELAUNCH_EVERY_MS = 700L

/**
 * When to bring the activity back while locked: [RELAUNCH_FIRST_MS] after it is left, then every
 * [RELAUNCH_EVERY_MS] until it is back or the lock is released. [relaunch] does the starting.
 * Every call must come from [scope]'s thread.
 */
class RelaunchSchedule(
    private val scope: CoroutineScope,
    private val locked: StateFlow<Boolean>,
    private val relaunch: () -> Unit,
    /** Receives what [relaunch] throws; the schedule carries on. */
    private val onError: (Exception) -> Unit = {},
) {
    private var job: Job? = null

    init {
        scope.launch {
            locked.collect { if (!it) activityBack() }
        }
    }

    /** The activity lost focus or stopped. Does nothing when not locked or already scheduled. */
    fun activityLeft() {
        if (!locked.value || job?.isActive == true) return
        job = scope.launch {
            delay(RELAUNCH_FIRST_MS)
            while (true) {
                try {
                    relaunch()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onError(e)
                }
                delay(RELAUNCH_EVERY_MS)
            }
        }
    }

    /** The activity is resumed and has focus (or the lock is released): no more relaunches. */
    fun activityBack() {
        job?.cancel()
        job = null
    }
}
