package app.backseat.child.ui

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

    /** How often each stage ran. */
    private val calls = IntArray(3)
    /** Loads that used a later stage: key, stage, what the earlier stages threw. */
    private val fallbacks = mutableListOf<Triple<String, Int, List<Throwable>>>()
    private val loaded = mutableListOf<Pair<String, Int>>()
    private val failures = mutableListOf<Pair<String, List<Throwable>>>()

    private fun TestScope.loader(
        maxBytes: Int = 1_000,
        first: suspend (String) -> ByteArray?,
        second: suspend (String) -> ByteArray? = { null },
        third: suspend (String) -> ByteArray? = { null },
    ) = OnceLoader<String>(
        scope = backgroundScope,
        maxBytes = maxBytes,
        stages = listOf(
            { calls[0]++; first(it) },
            { calls[1]++; second(it) },
            { calls[2]++; third(it) },
        ),
        onLoaded = { key, stage, errors, _ ->
            loaded += key to stage
            if (stage > 0) fallbacks += Triple(key, stage, errors)
        },
        onFailed = { key, errors -> failures += key to errors },
    )

    @Test fun twoConcurrentRequestsLoadOnceAndBothGetTheResult() = runTest {
        val gate = CompletableDeferred<ByteArray>()
        val loader = loader(first = { gate.await() })
        val one = async { loader.get("a", "a-uri") }
        val two = async { loader.get("a", "a-uri") }
        runCurrent()
        assertEquals(1, calls[0])
        val bytes = byteArrayOf(1, 2, 3)
        gate.complete(bytes)
        assertSame(bytes, one.await())
        assertSame(bytes, two.await())
        assertEquals(1, calls[0])
    }

    @Test fun aResultIsKeptAndNotLoadedAgain() = runTest {
        val loader = loader(first = { byteArrayOf(7) })
        loader.get("a", "a-uri")
        assertArrayEquals(byteArrayOf(7), loader.get("a", "a-uri"))
        assertEquals(listOf(1, 0, 0), calls.toList())
        assertEquals(listOf("a" to 0), loaded)
        assertTrue(fallbacks.isEmpty())
    }

    @Test fun aCancellationInsideAStageIsThatStagesFailure() = runTest {
        val internal = java.util.concurrent.CancellationException("cancelled inside the extractor")
        val loader = loader(first = { null }, second = { throw internal }, third = { byteArrayOf(6) })
        assertArrayEquals(byteArrayOf(6), loader.get("a", "a-uri"))
        assertEquals(listOf(Triple("a", 2, listOf<Throwable>(internal))), fallbacks)
    }

    @Test fun aCancellationInsideTheLastStageIsRememberedAsFailure() = runTest {
        val loader = loader(first = { null }, third = { throw java.util.concurrent.CancellationException("internal") })
        assertNull(loader.get("a", "a-uri"))
        assertNull(loader.get("a", "a-uri"))
        assertEquals(listOf(1, 1, 1), calls.toList())
        assertEquals(1, failures.size)
    }

    @Test fun aThrowingFirstStageFallsThroughToTheSecond() = runTest {
        val broken = IOException("Failed to create image decoder")
        val loader = loader(first = { throw broken }, second = { byteArrayOf(9) })
        assertArrayEquals(byteArrayOf(9), loader.get("a", "a-uri"))
        assertEquals(listOf(1, 1, 0), calls.toList())
        assertEquals(listOf(Triple("a", 1, listOf<Throwable>(broken))), fallbacks)
        assertTrue(failures.isEmpty())
        assertArrayEquals(byteArrayOf(9), loader.get("a", "a-uri"))
        assertEquals(listOf(1, 1, 0), calls.toList())
    }

    @Test fun aFirstStageWithNoResultFallsThroughToTheSecond() = runTest {
        val loader = loader(first = { null }, second = { byteArrayOf(4) })
        assertArrayEquals(byteArrayOf(4), loader.get("a", "a-uri"))
        assertEquals(listOf(Triple("a", 1, emptyList<Throwable>())), fallbacks)
    }

    @Test fun theFirstTwoFailingFallsThroughToTheThird() = runTest {
        val one = IOException("platform")
        val loader = loader(first = { throw one }, second = { null }, third = { byteArrayOf(8) })
        assertArrayEquals(byteArrayOf(8), loader.get("a", "a-uri"))
        assertEquals(listOf(1, 1, 1), calls.toList())
        assertEquals(listOf(Triple("a", 2, listOf<Throwable>(one))), fallbacks)
        assertTrue(failures.isEmpty())
    }

    @Test fun allFailingGivesNullOnceAndIsNotTriedAgain() = runTest {
        val one = IOException("platform")
        val two = IllegalStateException("retriever")
        val three = IOException("extractor timed out")
        val loader = loader(first = { throw one }, second = { throw two }, third = { throw three })
        assertNull(loader.get("a", "a-uri"))
        assertNull(loader.get("a", "a-uri"))
        assertNull(loader.get("a", "a-uri"))
        assertEquals(listOf(1, 1, 1), calls.toList())
        assertEquals(listOf("a" to listOf<Throwable>(one, two, three)), failures)
        assertTrue(fallbacks.isEmpty())
    }

    @Test fun aFailureOfOneKeyDoesNotAffectAnother() = runTest {
        val loader = loader(first = { uri -> if (uri == "bad-uri") null else byteArrayOf(1) })
        assertNull(loader.get("bad", "bad-uri"))
        assertArrayEquals(byteArrayOf(1), loader.get("good", "good-uri"))
    }

    @Test fun aCallerThatGoesAwayDoesNotCancelTheLoadForOthers() = runTest {
        val gate = CompletableDeferred<ByteArray>()
        val loader = loader(first = { gate.await() })
        val leaving = async { loader.get("a", "a-uri") }
        val staying = async { loader.get("a", "a-uri") }
        runCurrent()
        leaving.cancel()
        runCurrent()
        gate.complete(byteArrayOf(5))
        assertArrayEquals(byteArrayOf(5), staying.await())
        assertEquals(1, calls[0])
    }

    @Test fun leastRecentlyUsedResultsAreDroppedBeyondTheLimit() = runTest {
        val loader = loader(maxBytes = 10, first = { ByteArray(4) })
        loader.get("a", "a-uri")
        loader.get("b", "b-uri")
        loader.get("a", "a-uri") // a is now the most recent
        loader.get("c", "c-uri") // 12 bytes: b goes
        assertEquals(3, calls[0])
        loader.get("a", "a-uri")
        assertEquals(3, calls[0])
        loader.get("b", "b-uri")
        assertEquals(4, calls[0])
    }
}
