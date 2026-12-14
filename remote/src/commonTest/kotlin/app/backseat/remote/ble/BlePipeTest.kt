package app.backseat.remote.ble

import app.backseat.protocol.BleFraming
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BlePipeTest {
    private class Rig(fragment: Int) {
        val player = FakePlayer("p").apply { maxFragment = fragment }
        val central = FakeBleCentral().apply { add(player) }
        lateinit var connection: FakeBleConnection
        lateinit var pipe: BlePipe

        suspend fun open() {
            connection = central.connect("p") as FakeBleConnection
            connection.subscribe()
            pipe = BlePipe(connection)
        }
    }

    private suspend fun TestScope.rig(fragment: Int = 20): Rig = Rig(fragment).also { it.open() }

    /** Bytes the player takes for no message of its protocol: they are only put together, never answered. */
    private fun message(size: Int) = ByteArray(size) { if (it == 0) 0x7F else (it * 7).toByte() }

    @Test fun messagesAreCutAndJoinedAt20And180Bytes() = runTest {
        for (fragment in listOf(20, 180)) {
            val r = rig(fragment)
            val out = message(1_000)
            assertTrue(r.pipe.send(out))
            assertTrue(r.connection.written.all { it.size <= fragment })
            assertEquals((1_000 + fragment - 2) / (fragment - 1), r.connection.written.size, "every fragment but the last is full")
            assertContentEquals(out, r.connection.received.single())
            // And the other way: the player's fragments are one message again.
            val back = message(700)
            r.connection.fragments(*BleFraming.split(back, fragment).toTypedArray())
            runCurrent()
            assertContentEquals(back, r.pipe.incoming.tryReceive().getOrNull())
            assertTrue(r.pipe.incoming.tryReceive().isFailure, "one message, once")
        }
    }

    @Test fun twoMessagesSentAtOnceGoOutOneAfterTheOther() = runTest {
        val r = rig()
        val a = async { r.pipe.send(message(100)) }
        val b = async { r.pipe.send(message(60).also { it[1] = 1 }) }
        assertTrue(a.await() && b.await())
        assertEquals(2, r.connection.received.size)
        assertFalse(r.central.overlapped)
    }

    @Test fun aFailedWriteClosesThePipeAndSendIsFalse() = runTest {
        val r = rig()
        r.player.writeFailures = 1
        assertFalse(r.pipe.send(message(100)))
        assertTrue(r.connection.disconnected)
        runCurrent()
        assertTrue(r.pipe.incoming.tryReceive().isClosed)
        // From then on, nothing is written.
        val writes = r.connection.written.size
        assertFalse(r.pipe.send(message(10)))
        assertEquals(writes, r.connection.written.size)
    }

    @Test fun aFailureAfterTheFirstFragmentAlsoClosesIt() = runTest {
        // The rest of the message would never follow: the framing cannot give up on a message part-way.
        val r = rig()
        val sending = async { r.pipe.send(message(100)) }
        advanceTimeBy(7) // the first fragment is written at 5 ms
        r.player.writeFailures = 1
        assertFalse(sending.await())
        assertEquals(1, r.connection.written.size)
        assertTrue(r.connection.disconnected)
    }

    @Test fun aWriteThatNeverEndsIsGivenUpAfterFiveSeconds() = runTest {
        val r = rig()
        r.player.writeHangs = true
        val sending = async { r.pipe.send(message(10)) }
        advanceTimeBy(4_999)
        assertFalse(sending.isCompleted)
        advanceTimeBy(2)
        assertFalse(sending.await())
        assertTrue(r.connection.disconnected)
    }

    @Test fun aSendCancelledPartWayEndsTheConnection() = runTest {
        val r = rig()
        val sending = launch { r.pipe.send(message(100)) }
        advanceTimeBy(7)
        sending.cancel()
        runCurrent()
        assertTrue(r.connection.disconnected)
        assertFalse(r.pipe.send(message(10)))
    }

    @Test fun activityTicksPerFragment() = runTest {
        val r = rig()
        var ticks = 0
        backgroundScope.launch { r.pipe.activity.collect { ticks++ } }
        runCurrent()
        repeat(3) {
            r.connection.fragments(byteArrayOf(it.toByte(), 1, 2)) // parts of a message still on its way
            runCurrent()
        }
        assertEquals(3, ticks)
        assertNull(r.pipe.incoming.tryReceive().getOrNull())
    }

    @Test fun aPipeNobodyReadsIsClosedRatherThanGrowing() = runTest {
        val r = rig()
        val one = byteArrayOf(0x80.toByte(), 1, 2, 3) // a whole message in one fragment
        repeat(BlePipe.MAX_UNREAD) { r.connection.fragments(one) }
        runCurrent()
        assertFalse(r.connection.disconnected) // that many may wait
        r.connection.fragments(one)
        runCurrent()
        assertTrue(r.connection.disconnected) // one more: nobody reads it, so the connection ends
        var kept = 0
        while (r.pipe.incoming.tryReceive().isSuccess) kept++
        assertEquals(BlePipe.MAX_UNREAD, kept) // what came in order is still there, then the end
        assertTrue(r.pipe.incoming.tryReceive().isClosed)
    }

    @Test fun closingEndsIncomingAndTheConnection() = runTest {
        val r = rig()
        r.pipe.close()
        r.pipe.close() // twice is fine
        runCurrent()
        assertTrue(r.pipe.incoming.tryReceive().isClosed)
        assertTrue(r.connection.disconnected)
        assertFalse(r.pipe.send(message(10)))
        assertTrue(r.connection.written.isEmpty())
    }

    @Test fun theConnectionEndingClosesIncoming() = runTest {
        val r = rig()
        r.connection.drop()
        runCurrent()
        assertTrue(r.pipe.incoming.tryReceive().isClosed)
        assertFalse(r.pipe.send(message(10)))
    }
}
