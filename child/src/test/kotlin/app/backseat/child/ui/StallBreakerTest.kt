package app.backseat.child.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class StallBreakerTest {

    private var opened = 0
    private val breaker = StallBreaker(timeoutMs = 10_000, onOpened = { opened++ })

    private suspend fun assertStalled(block: suspend () -> Unit) {
        try {
            block()
            fail("expected StalledException")
        } catch (e: StalledException) {
            // expected
        }
    }

    @Test fun aCallThatFinishesInTimeReturnsItsResult() = runTest {
        assertEquals(42, breaker.call { 42 })
        assertFalse(breaker.isOpen)
    }

    @Test fun theFirstTimeoutOpensTheBreaker() = runTest {
        assertStalled { breaker.call { awaitCancellation() } }
        assertTrue(breaker.isOpen)
        assertEquals(10_000L, currentTime)
        assertEquals(1, opened)
    }

    @Test fun laterCallsFailAtOnceWithoutRunning() = runTest {
        assertStalled { breaker.call { awaitCancellation() } }
        val before = currentTime
        var ran = 0
        repeat(3) { assertStalled { breaker.call { ran++ } } }
        assertEquals(0, ran)
        assertEquals(before, currentTime)
        assertEquals(1, opened)
    }

    @Test fun aCallWaitingBehindTheStalledOneFailsAsSoonAsItOpens() = runTest {
        val stuck = async { runCatching { breaker.call { awaitCancellation() } } }
        runCurrent()
        var ran = false
        val waiting = async { runCatching { breaker.call { ran = true } } }
        runCurrent()
        assertTrue(stuck.await().exceptionOrNull() is StalledException)
        assertTrue(waiting.await().exceptionOrNull() is StalledException)
        assertFalse(ran)
        assertEquals(10_000L, currentTime)
    }

    @Test fun anOrdinaryFailureLeavesTheBreakerClosed() = runTest {
        val broken = IOException("cannot decode this file")
        val thrown = runCatching { breaker.call<Unit> { throw broken } }.exceptionOrNull()
        // Compared by message: coroutines may hand back a copy of the exception with a recovered stack trace.
        assertEquals(broken.message, thrown?.message)
        assertFalse(breaker.isOpen)
        assertEquals(7, breaker.call { 7 })
        assertEquals(0, opened)
    }

    @Test fun callsRunOneAtATime() = runTest {
        val gate = CompletableDeferred<Unit>()
        var running = 0
        var most = 0
        val calls = List(3) {
            async {
                breaker.call {
                    running++
                    most = maxOf(most, running)
                    gate.await()
                    running--
                }
            }
        }
        runCurrent()
        gate.complete(Unit)
        calls.forEach { it.await() }
        assertEquals(1, most)
    }
}
