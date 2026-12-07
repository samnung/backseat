package app.carapp.child.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Loads byte results per key with a fallback, and remembers the outcome.
 *
 * - At most one load per key runs at a time; callers asking for a key already being loaded wait for that load.
 * - [primary] is tried first; if it throws or returns null, [fallback] is tried.
 * - A result is kept in memory (least recently used dropped beyond [maxBytes]); a key for which both
 *   fail is remembered as failed and not tried again, and [onFailed] is called once for it.
 *
 * Loads run in [scope], not in the caller, so a caller that goes away does not cancel a load others wait for.
 */
class OnceLoader<S>(
    private val scope: CoroutineScope,
    private val maxBytes: Int,
    private val primary: suspend (S) -> ByteArray?,
    private val fallback: suspend (S) -> ByteArray?,
    /** [primary] failed and [fallback] produced the result; [error] is what [primary] threw, if anything. */
    private val onFallback: (key: String, error: Throwable?) -> Unit = { _, _ -> },
    /** Both failed; called once per key. [errors] holds what they threw. */
    private val onFailed: (key: String, errors: List<Throwable>) -> Unit = { _, _ -> },
) {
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
            result = attempt(primary, source, errors)
            if (result == null) {
                result = attempt(fallback, source, errors)
                if (result != null) onFallback(key, errors.firstOrNull())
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

    private suspend fun attempt(source: suspend (S) -> ByteArray?, value: S, errors: MutableList<Throwable>): ByteArray? =
        try {
            source(value)
        } catch (e: CancellationException) {
            throw e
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
