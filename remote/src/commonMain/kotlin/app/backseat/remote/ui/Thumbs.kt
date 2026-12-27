package app.backseat.remote.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

/**
 * Thumbnails fetched through [fetch], decoded with Skia and kept (at most [capacity], least
 * recently used out first). One fetch per id at a time, and at most [maxConcurrentFetches] in all; the
 * fetch survives its first caller going away while another waits for it, and is cancelled once nobody
 * does, so rows scrolled past leave the queue instead of being fetched one after another. A missing or
 * undecodable thumbnail is `null` and is not cached, so a later request tries again.
 * Make a new instance when the connected host changes.
 */
class Thumbs(
    private val fetch: suspend (String) -> ByteArray?,
    private val capacity: Int = 100,
    maxConcurrentFetches: Int = 4,
) {
    // All state below is touched only on [serial].
    private val serial = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)
    private val cache = LinkedHashMap<String, ImageBitmap>()
    private val fetchSlots = Semaphore(maxConcurrentFetches)
    private val inFlight = HashMap<String, Load>()

    private class Load(val image: Deferred<ImageBitmap?>) {
        var waiting = 0
    }

    suspend fun get(id: String): ImageBitmap? = withContext(serial) {
        cache.remove(id)?.let { hit ->
            cache[id] = hit
            return@withContext hit
        }
        val load = inFlight.getOrPut(id) { Load(scope.async { load(id) }) }
        load.waiting++
        try {
            load.image.await()
        } finally {
            load.waiting--
            if (inFlight[id] === load && (load.image.isCompleted || load.waiting == 0)) {
                inFlight.remove(id)
                load.image.cancel() // nobody waits for it any more; nothing when it is done
            }
        }
    }

    private suspend fun load(id: String): ImageBitmap? {
        val bytes = try {
            fetchSlots.withPermit { fetch(id) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        val image = bytes?.let { decode(it) }
        if (image != null) {
            cache[id] = image
            while (cache.size > capacity) cache.remove(cache.keys.first())
        }
        return image
    }

    private fun decode(bytes: ByteArray): ImageBitmap? = try {
        bytes.decodeToImageBitmap()
    } catch (e: Exception) {
        null
    }

    fun close() {
        scope.cancel()
    }
}

/**
 * The thumbnail of [id], or `null` while loading or when there is none. None may only mean that the
 * connection was gone for a moment, so it is asked for a few times more while it is on the screen.
 */
@Composable
internal fun rememberThumb(thumbs: Thumbs, id: String): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, thumbs, id) {
        for (wait in THUMB_RETRIES_MS) {
            value = thumbs.get(id)
            if (value != null) break
            delay(wait)
        }
    }
    return image
}

private val THUMB_RETRIES_MS = listOf(2_000L, 5_000L, 15_000L, 0L)
