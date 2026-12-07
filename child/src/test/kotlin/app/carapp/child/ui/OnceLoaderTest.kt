package app.carapp.child.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class OnceLoaderTest {

    private var primaryCalls = 0
    private var fallbackCalls = 0
    private val fallbacks = mutableListOf<Pair<String, Throwable?>>()
    private val failures = mutableListOf<Pair<String, List<Throwable>>>()

    private fun TestScope.loader(
        maxBytes: Int = 1_000,
        primary: suspend (String) -> ByteArray?,
        fallback: suspend (String) -> ByteArray? = { null },
    ) = OnceLoader<String>(
        scope = backgroundScope,
        maxBytes = maxBytes,
        primary = { primaryCalls++; primary(it) },
        fallback = { fallbackCalls++; fallback(it) },
        onFallback = { key, error -> fallbacks += key to error },
        onFailed = { key, errors -> failures += key to errors },
    )

    @Test fun twoConcurrentRequestsLoadOnceAndBothGetTheResult() = runTest {
        val gate = CompletableDeferred<ByteArray>()
        val loader = loader(primary = { gate.await() })
        val first = async { loader.get("a", "a-uri") }
        val second = async { loader.get("a", "a-uri") }
        runCurrent()
        assertEquals(1, primaryCalls)
        val bytes = byteArrayOf(1, 2, 3)
        gate.complete(bytes)
        assertSame(bytes, first.await())
        assertSame(bytes, second.await())
        assertEquals(1, primaryCalls)
    }

    @Test fun aResultIsKeptAndNotLoadedAgain() = runTest {
        val loader = loader(primary = { byteArrayOf(7) })
        loader.get("a", "a-uri")
        assertArrayEquals(byteArrayOf(7), loader.get("a", "a-uri"))
        assertEquals(1, primaryCalls)
    }

    @Test fun aThrowingPrimaryFallsThroughToTheFallback() = runTest {
        val broken = IOException("Failed to create image decoder")
        val loader = loader(primary = { throw broken }, fallback = { byteArrayOf(9) })
        assertArrayEquals(byteArrayOf(9), loader.get("a", "a-uri"))
        assertEquals(1, fallbackCalls)
        assertEquals(listOf("a" to broken), fallbacks)
        assertTrue(failures.isEmpty())
        assertArrayEquals(byteArrayOf(9), loader.get("a", "a-uri"))
        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test fun aPrimaryWithNoResultFallsThroughToTheFallback() = runTest {
        val loader = loader(primary = { null }, fallback = { byteArrayOf(4) })
        assertArrayEquals(byteArrayOf(4), loader.get("a", "a-uri"))
        assertEquals(listOf<Pair<String, Throwable?>>("a" to null), fallbacks)
    }

    @Test fun bothFailingGivesNullOnceAndIsNotTriedAgain() = runTest {
        val first = IOException("primary")
        val second = IllegalStateException("fallback")
        val loader = loader(primary = { throw first }, fallback = { throw second })
        assertNull(loader.get("a", "a-uri"))
        assertNull(loader.get("a", "a-uri"))
        assertNull(loader.get("a", "a-uri"))
        assertEquals(1, primaryCalls)
        assertEquals(1, fallbackCalls)
        assertEquals(listOf("a" to listOf<Throwable>(first, second)), failures)
    }

    @Test fun aFailureOfOneKeyDoesNotAffectAnother() = runTest {
        val loader = loader(primary = { uri -> if (uri == "bad-uri") null else byteArrayOf(1) })
        assertNull(loader.get("bad", "bad-uri"))
        assertArrayEquals(byteArrayOf(1), loader.get("good", "good-uri"))
    }

    @Test fun aCallerThatGoesAwayDoesNotCancelTheLoadForOthers() = runTest {
        val gate = CompletableDeferred<ByteArray>()
        val loader = loader(primary = { gate.await() })
        val leaving = async { loader.get("a", "a-uri") }
        val staying = async { loader.get("a", "a-uri") }
        runCurrent()
        leaving.cancel()
        runCurrent()
        gate.complete(byteArrayOf(5))
        assertArrayEquals(byteArrayOf(5), staying.await())
        assertEquals(1, primaryCalls)
    }

    @Test fun leastRecentlyUsedResultsAreDroppedBeyondTheLimit() = runTest {
        val loader = loader(maxBytes = 10, primary = { ByteArray(4) })
        loader.get("a", "a-uri")
        loader.get("b", "b-uri")
        loader.get("a", "a-uri") // a is now the most recent
        loader.get("c", "c-uri") // 12 bytes: b goes
        assertEquals(3, primaryCalls)
        loader.get("a", "a-uri")
        assertEquals(3, primaryCalls)
        loader.get("b", "b-uri")
        assertEquals(4, primaryCalls)
    }
}
