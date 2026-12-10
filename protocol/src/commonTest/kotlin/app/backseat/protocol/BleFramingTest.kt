package app.backseat.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BleFramingTest {

    /** [size] bytes that differ from fragment to fragment, so a lost or repeated payload shows. */
    private fun message(size: Int): ByteArray = ByteArray(size) { (it * 7 + it / 251).toByte() }

    /** Feeds every fragment; returns what each call returned, in order. */
    private fun BleFraming.Assembler.feed(fragments: List<ByteArray>): List<ByteArray?> = fragments.map { accept(it) }

    private fun header(index: Int, last: Boolean): Byte = ((index and 0x7F) or (if (last) 0x80 else 0)).toByte()

    // --- split and assemble ---

    @Test fun roundTripsAtEveryFragmentSize() {
        for (maxFragment in listOf(2, 20, 182, 512)) {
            val payload = maxFragment - 1
            for (size in listOf(0, 1, payload - 1, payload, payload + 1, 3 * payload, 1000, 10_000)) {
                if (size < 0) continue
                val original = message(size)
                val fragments = BleFraming.split(original, maxFragment)
                fragments.forEach { assertTrue(it.size in 1..maxFragment, "fragment of ${it.size} at $maxFragment") }
                val results = BleFraming.Assembler().feed(fragments)
                // Nothing until the last fragment, then the whole message.
                results.dropLast(1).forEach { assertNull(it, "early result at $maxFragment/$size") }
                assertContentEquals(original, assertNotNull(results.last()), "at $maxFragment/$size")
            }
        }
    }

    @Test fun fragmentsAreFullExceptTheLast() {
        val fragments = BleFraming.split(message(50), maxFragment = 20)
        assertEquals(listOf(20, 20, 13), fragments.map { it.size }) // 19 + 19 + 12 payload bytes
    }

    @Test fun headersCountFromZeroAndMarkOnlyTheLast() {
        val fragments = BleFraming.split(message(50), maxFragment = 20)
        assertEquals(listOf(header(0, false), header(1, false), header(2, true)), fragments.map { it[0] })
    }

    @Test fun aMessageThatFitsIsOneFragment() {
        val original = message(19)
        val fragments = BleFraming.split(original, maxFragment = 20)
        assertEquals(1, fragments.size)
        assertEquals(0x80.toByte(), fragments[0][0])
        assertContentEquals(original, fragments[0].copyOfRange(1, fragments[0].size))
        assertContentEquals(original, BleFraming.Assembler().accept(fragments[0]))
    }

    @Test fun anEmptyMessageIsOneHeaderOnlyFragment() {
        val fragments = BleFraming.split(ByteArray(0), maxFragment = 20)
        assertEquals(1, fragments.size)
        assertContentEquals(byteArrayOf(0x80.toByte()), fragments[0])
        assertContentEquals(ByteArray(0), BleFraming.Assembler().accept(fragments[0]))
    }

    @Test fun indexWrapsAfter128Fragments() {
        val original = message(300)
        val fragments = BleFraming.split(original, maxFragment = 2) // one payload byte each
        assertEquals(300, fragments.size)
        fragments.forEachIndexed { i, f -> assertEquals(header(i % 128, i == 299), f[0], "fragment $i") }
        assertEquals(0x00.toByte(), fragments[128][0])
        assertEquals(0x7F.toByte(), fragments[127][0])
        assertContentEquals(original, BleFraming.Assembler().feed(fragments).last())
    }

    @Test fun afterIndex127AnIndexZeroContinuesTheMessage() {
        val original = message(200)
        val fragments = BleFraming.split(original, maxFragment = 2)
        val assembler = BleFraming.Assembler()
        fragments.take(128).forEach { assertNull(assembler.accept(it)) }
        // Index 0 again, and expected: the same message goes on rather than starting over.
        assertEquals(0x00.toByte(), fragments[128][0])
        val results = fragments.drop(128).map { assembler.accept(it) }
        assertContentEquals(original, results.last())
    }

    @Test fun anIndexZeroBeforeTheWrapStartsOver() {
        val assembler = BleFraming.Assembler()
        val fragments = BleFraming.split(message(200), maxFragment = 2)
        fragments.take(127).forEach { assertNull(assembler.accept(it)) } // indices 0..126; 127 expected
        val other = message(5)
        assertContentEquals(other, assembler.feed(BleFraming.split(other, maxFragment = 2)).last())
    }

    @Test fun maxFragmentBelowTwoIsRefused() {
        assertFailsWith<IllegalArgumentException> { BleFraming.split(message(5), maxFragment = 1) }
        assertFailsWith<IllegalArgumentException> { BleFraming.split(message(5), maxFragment = 0) }
    }

    @Test fun anAssemblerTakesMessageAfterMessage() {
        val assembler = BleFraming.Assembler()
        repeat(3) { n ->
            val original = message(100 + n)
            assertContentEquals(original, assembler.feed(BleFraming.split(original, 20)).last())
        }
    }

    // --- the assembler's rules ---

    @Test fun indexZeroStartsANewMessageAndDropsTheUnfinishedOne() {
        val assembler = BleFraming.Assembler()
        val first = BleFraming.split(message(100), 20)
        val second = message(60)
        assembler.feed(first.take(3))
        val results = assembler.feed(BleFraming.split(second, 20))
        assertContentEquals(second, results.last())
        results.dropLast(1).forEach { assertNull(it) }
    }

    @Test fun anUnexpectedIndexDropsTheUnfinishedMessageAndIsIgnored() {
        val assembler = BleFraming.Assembler()
        val fragments = BleFraming.split(message(100), 20) // 6 fragments
        assertNull(assembler.accept(fragments[0]))
        assertNull(assembler.accept(fragments[2])) // 1 skipped: the message is gone
        // The rest of it, last fragment included, is ignored: nothing is in progress.
        fragments.drop(1).forEach { assertNull(assembler.accept(it)) }
        // The next message is assembled as usual.
        val next = message(30)
        assertContentEquals(next, assembler.feed(BleFraming.split(next, 20)).last())
    }

    @Test fun aRepeatedFragmentDropsTheMessage() {
        val assembler = BleFraming.Assembler()
        val fragments = BleFraming.split(message(100), 20)
        assertNull(assembler.accept(fragments[0]))
        assertNull(assembler.accept(fragments[1]))
        assertNull(assembler.accept(fragments[1]))
        fragments.drop(2).forEach { assertNull(assembler.accept(it)) }
    }

    @Test fun anUnexpectedIndexZeroStartsTheNextMessage() {
        val assembler = BleFraming.Assembler()
        assertNull(assembler.accept(BleFraming.split(message(100), 20)[0]))
        // Expected index 1, got a one-fragment message (index 0, last): it is taken.
        val single = message(10)
        assertContentEquals(single, assembler.accept(BleFraming.split(single, 20).single()))
    }

    @Test fun aContinuationWithNoStartIsIgnored() {
        val assembler = BleFraming.Assembler()
        val fragments = BleFraming.split(message(100), 20)
        fragments.drop(1).forEach { assertNull(assembler.accept(it)) }
    }

    @Test fun anEmptyFragmentIsIgnored() {
        val assembler = BleFraming.Assembler()
        assertNull(assembler.accept(ByteArray(0)))
        val original = message(50)
        val fragments = BleFraming.split(original, 20)
        assertNull(assembler.accept(fragments[0]))
        assertNull(assembler.accept(ByteArray(0))) // neither drops the message nor counts as a fragment
        assertNull(assembler.accept(fragments[1]))
        assertContentEquals(original, assembler.accept(fragments[2]))
    }

    @Test fun aMessageOfExactlyTheLimitIsTaken() {
        val original = message(BLE_MAX_MESSAGE_BYTES)
        val assembler = BleFraming.Assembler()
        assertContentEquals(original, assembler.feed(BleFraming.split(original, 512)).last())
        assertFalse(assembler.droppedTooLarge)
    }

    @Test fun aMessageGrowingBeyondTheLimitIsDropped() {
        val assembler = BleFraming.Assembler()
        val fragments = BleFraming.split(message(BLE_MAX_MESSAGE_BYTES + 1), 512)
        var dropped = 0
        fragments.forEach {
            assertNull(assembler.accept(it))
            if (assembler.droppedTooLarge) dropped++
        }
        assertEquals(1, dropped) // reported once, on the fragment that went over
        // The next message is assembled as usual.
        val next = message(1000)
        assertContentEquals(next, assembler.feed(BleFraming.split(next, 512)).last())
        assertFalse(assembler.droppedTooLarge)
    }

    @Test fun theLimitCanBeLowered() {
        val assembler = BleFraming.Assembler(maxBytes = 10)
        assertContentEquals(message(10), assembler.feed(BleFraming.split(message(10), 4)).last())
        assertNull(assembler.feed(BleFraming.split(message(11), 4)).last())
        assertTrue(assembler.droppedTooLarge)
    }

    @Test fun limitsAreAsAgreed() {
        assertEquals(128 * 1024, BLE_MAX_MESSAGE_BYTES)
        assertEquals(1, BLE_LINK_VERSION)
    }
}
