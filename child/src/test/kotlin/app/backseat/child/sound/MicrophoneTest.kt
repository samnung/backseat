package app.backseat.child.sound

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** When the microphone records, whatever the recorder is. */
@OptIn(ExperimentalCoroutinesApi::class)
class MicrophoneTest {

    /** Says 1, 2, 3 … one chunk each 40 ms; [silenced] and [broken] act as Android does. */
    private inner class FakeRecording : Recording {
        private var said = 0
        var closed = false

        override suspend fun read(): ByteArray? {
            delay(40)
            if (broken) throw IOException("dead object")
            said++
            return if (silenced) null else byteArrayOf(said.toByte())
        }

        override fun close() {
            closed = true
        }
    }

    private val recordings = mutableListOf<FakeRecording>()
    private var refuse = false
    private var broken = false
    private var silenced = false
    private val logs = mutableListOf<String>()

    private fun TestScope.microphone() = Microphone(
        open = {
            if (refuse) throw IOException("in use")
            FakeRecording().also { recordings += it }
        },
        scope = backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        log = { logs += it },
    )

    private fun TestScope.listen(microphone: Microphone, heard: MutableList<Int>): Job {
        val job = backgroundScope.launch { microphone.chunks.collect { heard += it.single().toInt() } }
        runCurrent()
        return job
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun recordsOnceForEverybodyAndOnlyWhileSomebodyListens() = runTest {
        val microphone = microphone()
        advance(10_000)
        assertTrue(recordings.isEmpty())
        val a = mutableListOf<Int>()
        val b = mutableListOf<Int>()
        val first = listen(microphone, a)
        advance(80)
        val second = listen(microphone, b)
        advance(80)
        assertEquals(listOf(1, 2, 3, 4), a)
        assertEquals(listOf(3, 4), b)
        assertEquals(1, recordings.size)
        first.cancel()
        advance(1_000)
        assertTrue(!recordings.single().closed)
        second.cancel()
        advance(100)
        assertTrue(recordings.single().closed)
        advance(10_000)
        assertEquals(1, recordings.size)
    }

    @Test fun aNewListenerNeverHearsWhatWasSaidBefore() = runTest {
        val microphone = microphone()
        val first = listen(microphone, mutableListOf())
        advance(400)
        first.cancel()
        advance(100)
        val heard = mutableListOf<Int>()
        listen(microphone, heard)
        advance(80)
        assertEquals(listOf(1, 2), heard) // a recording of its own, from its start
        assertEquals(2, recordings.size)
    }

    @Test fun aRecorderThatCannotOpenIsTriedAgain() = runTest {
        refuse = true
        val heard = mutableListOf<Int>()
        listen(microphone(), heard)
        advance(1_900)
        refuse = false
        assertTrue(heard.isEmpty())
        advance(200)
        assertEquals(1, recordings.size)
        assertTrue(heard.isNotEmpty())
        assertEquals(1, logs.size)
    }

    @Test fun aRecorderThatBreaksIsClosedAndOpenedAgain() = runTest {
        val heard = mutableListOf<Int>()
        listen(microphone(), heard)
        advance(80)
        broken = true
        advance(40)
        assertTrue(recordings.single().closed)
        broken = false
        advance(2_080)
        assertEquals(2, recordings.size)
        assertEquals(listOf(1, 2, 1, 2), heard)
    }

    /** Android hands a silenced app zeros: passed on, the remote would play them and never beep. */
    @Test fun aSilencedMicrophoneSendsNothingInsteadOfSilence() = runTest {
        silenced = true
        val heard = mutableListOf<Int>()
        listen(microphone(), heard)
        advance(1_000)
        assertTrue(heard.isEmpty())
        silenced = false
        advance(80)
        assertEquals(listOf(26, 27), heard)
        assertEquals(1, recordings.size)
    }
}
