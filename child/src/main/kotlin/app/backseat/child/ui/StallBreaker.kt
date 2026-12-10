package app.backseat.child.ui

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** A call refused, or abandoned, because the work it guards has stalled. */
class StalledException(message: String) : IOException(message)

/**
 * Runs calls one at a time, each with a [timeoutMs] limit. The first call that runs out of time opens
 * the breaker: from then on every call fails at once with [StalledException], without running, for
 * the life of this object. A call that fails in an ordinary way (throws) leaves the breaker closed.
 *
 * For work that, once stuck, stays stuck (Media3's frame extractor queues every later request behind
 * a stuck one), so that waiting again would only cost another [timeoutMs] per call.
 */
class StallBreaker(
    private val timeoutMs: Long,
    /** Called once, when the breaker opens. */
    private val onOpened: () -> Unit = {},
) {
    @Volatile
    var isOpen = false
        private set

    private val oneAtATime = Mutex()

    suspend fun <T> call(block: suspend () -> T): T {
        if (isOpen) throw StalledException("stopped after an earlier stall")
        return oneAtATime.withLock {
            // A caller that waited here behind the call that stalled fails at once too.
            if (isOpen) throw StalledException("stopped after an earlier stall")
            val outcome = withTimeoutOrNull(timeoutMs) { Done(block()) }
            if (outcome == null) {
                isOpen = true
                onOpened()
                throw StalledException("no result within $timeoutMs ms")
            }
            outcome.value
        }
    }

    private class Done<T>(val value: T)
}
