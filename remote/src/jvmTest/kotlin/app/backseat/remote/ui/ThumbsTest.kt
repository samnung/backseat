package app.backseat.remote.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ThumbsTest {
    private val png = pngBytes()

    @Test fun sameIdIsNeverFetchedTwiceAtOnce() = runBlocking {
        val calls = AtomicInteger()
        val thumbs = Thumbs(fetch = { calls.incrementAndGet(); delay(100); png })
        val all = (1..5).map { async { thumbs.get("a") } }.awaitAll()
        assertEquals(1, calls.get())
        all.forEach { assertNotNull(it) }
        thumbs.close()
    }

    @Test fun decodedImageIsKept() = runBlocking {
        val calls = AtomicInteger()
        val thumbs = Thumbs(fetch = { calls.incrementAndGet(); png })
        thumbs.get("a"); thumbs.get("a")
        assertEquals(1, calls.get())
        thumbs.close()
    }

    @Test fun missingAndBrokenThumbnailsAreNullAndRetried() = runBlocking {
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val thumbs = Thumbs(fetch = { id ->
            calls.getOrPut(id) { AtomicInteger() }.incrementAndGet()
            if (id == "broken") byteArrayOf(1, 2, 3) else null
        })
        assertNull(thumbs.get("none"))
        assertNull(thumbs.get("broken"))
        assertNull(thumbs.get("none"))
        assertEquals(2, calls["none"]!!.get())
        assertEquals(1, calls["broken"]!!.get())
        thumbs.close()
    }

    @Test fun fetchThatThrowsIsNull() = runBlocking {
        val thumbs = Thumbs(fetch = { error("network") })
        assertNull(thumbs.get("a"))
        thumbs.close()
    }

    @Test fun keepsAtMostCapacityImagesLeastRecentlyUsedOut() = runBlocking {
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        val thumbs = Thumbs(fetch = { id -> calls.getOrPut(id) { AtomicInteger() }.incrementAndGet(); png }, capacity = 100)
        for (i in 0 until 100) thumbs.get("v$i")
        thumbs.get("v0") // v0 is now the most recently used; v1 is the oldest
        thumbs.get("v100") // evicts v1
        thumbs.get("v0")
        assertEquals(1, calls["v0"]!!.get())
        thumbs.get("v1")
        assertEquals(2, calls["v1"]!!.get())
        thumbs.close()
    }

    @Test fun firstCallerGoingAwayDoesNotLoseTheFetch() = runBlocking {
        val calls = AtomicInteger()
        val thumbs = Thumbs(fetch = { calls.incrementAndGet(); delay(200); png })
        val first = async { thumbs.get("a") }
        delay(50)
        val second = async { thumbs.get("a") }
        delay(20)
        first.cancel()
        assertNotNull(second.await())
        assertEquals(1, calls.get())
        thumbs.close()
    }

    @Test fun aFetchNobodyWaitsForAnyMoreIsDropped() = runBlocking {
        // The list is scrolled past ten rows faster than their pictures come.
        val started = ConcurrentHashMap.newKeySet<String>()
        val dropped = AtomicInteger()
        val slow = AtomicBoolean(true)
        val thumbs = Thumbs(fetch = { id ->
            started += id
            try {
                if (slow.get()) delay(10_000)
                png
            } catch (e: CancellationException) {
                dropped.incrementAndGet()
                throw e
            }
        }, maxConcurrentFetches = 1)
        val rows = (1..10).map { async { thumbs.get("v$it") } }
        delay(100)
        rows.forEach { it.cancel() }
        delay(100)
        assertEquals(setOf("v1"), started) // the others never got their turn, and never will
        assertEquals(1, dropped.get()) // the one under way went too
        // A row that comes back is fetched afresh.
        slow.set(false)
        assertNotNull(thumbs.get("v5"))
        assertEquals(setOf("v1", "v5"), started)
        thumbs.close()
    }

    @Test fun atMostFourFetchesAtATime() = runBlocking {
        val now = AtomicInteger()
        val peak = AtomicInteger()
        val thumbs = Thumbs(fetch = {
            val n = now.incrementAndGet()
            peak.updateAndGet { maxOf(it, n) }
            delay(100)
            now.decrementAndGet()
            png
        })
        (1..10).map { async { thumbs.get("v$it") } }.awaitAll().forEach { assertNotNull(it) }
        assertEquals(4, peak.get())
        thumbs.close()
    }
}
