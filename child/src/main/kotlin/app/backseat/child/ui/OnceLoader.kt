package app.backseat.child.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * Loads byte results per key through a chain of stages, and remembers the outcome.
 *
 * - At most one load per key runs at a time; callers asking for a key already being loaded wait for that load.
 * - The [stages] are tried in order; a stage that throws or returns null passes on to the next.
 * - A result is kept in memory (least recently used dropped beyond [maxBytes]); a key for which every
 *   stage fails is remembered as failed and not tried again, and [onFailed] is called once for it.
 *
 * Loads run in [scope], not in the caller, so a caller that goes away does not cancel a load others wait for.
 */
class OnceLoader<S>(
    private val scope: CoroutineScope,
    private val maxBytes: Int,
    private val stages: List<suspend (S) -> ByteArray?>,
    /**
     * Stage [stage] (counted from 0) produced [bytes]; the earlier stages gave nothing, throwing [errors].
     * Called once per load, before the result is handed out.
     */
    private val onLoaded: (key: String, stage: Int, errors: List<Throwable>, bytes: ByteArray) -> Unit = { _, _, _, _ -> },
    /** Every stage failed; called once per key. [errors] holds what they threw. */
    private val onFailed: (key: String, errors: List<Throwable>) -> Unit = { _, _ -> },
) {
    init {
        require(stages.isNotEmpty()) { "at least one stage" }
    }

    // All guarded by `this`.
    private val results = LinkedHashMap<String, ByteArray>(16, 0.75f, true) // access order: eldest = least recent
    private var resultBytes = 0
    private val failed = HashSet<String>()
    private val inFlight = HashMap<String, Deferred<ByteArray?>>()

    /** The result for [key], loading it from [source] if it is neither known nor failed. */
    suspend fun get(key: String, source: S): ByteArray? {
        val load = synchronized(this) {
            results[key]?.let { return it }
            if (key in failed) return null
            // Lazy: it starts in await(), outside this lock, even on a dispatcher that runs it at once.
            inFlight.getOrPut(key) { scope.async(start = CoroutineStart.LAZY) { load(key, source) } }
        }
        return load.await()
    }

    private suspend fun load(key: String, source: S): ByteArray? {
        val errors = mutableListOf<Throwable>()
        var result: ByteArray? = null
        var finished = false // false if the load was cancelled: then nothing is remembered
        try {
            for ((index, stage) in stages.withIndex()) {
                result = attempt(stage, source, errors)
                if (result != null) {
                    onLoaded(key, index, errors.toList(), result)
                    break
                }
            }
            finished = true
        } finally {
            synchronized(this) {
                inFlight.remove(key)
                if (result != null) remember(key, result) else if (finished) failed += key
            }
        }
        if (result == null) onFailed(key, errors)
        return result
    }

    private suspend fun attempt(stage: suspend (S) -> ByteArray?, value: S, errors: MutableList<Throwable>): ByteArray? =
        try {
            stage(value)
        } catch (e: CancellationException) {
            // Only our own cancellation ends the load; a stage's internal cancellation is its failure.
            if (!currentCoroutineContext().isActive) throw e
            errors += e
            null
        } catch (e: Exception) {
            errors += e
            null
        }

    private fun remember(key: String, bytes: ByteArray) {
        results.put(key, bytes)?.let { resultBytes -= it.size }
        resultBytes += bytes.size
        val eldest = results.entries.iterator()
        while (resultBytes > maxBytes && eldest.hasNext()) {
            val entry = eldest.next()
            if (entry.key == key) continue // keep the one just made, even if it alone is over the limit
            resultBytes -= entry.value.size
            eldest.remove()
        }
    }
}
