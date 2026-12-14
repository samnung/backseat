package app.backseat.protocol.secure

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SealTest {
    private val keys = SealKeys(
        enc = ByteArray(32) { it.toByte() },
        mac = ByteArray(32) { (0x20 + it).toByte() },
    )

    @Test
    fun sealsWithTheCounterLayoutOfTheSpec() {
        val sealed = Sealer(keys, first = 1).seal(ByteArray(40) { it.toByte() })
        assertEquals(
            "511cd7ec9e6d2d7aac969bc3604274cc50d42efc86fa3b73277a91993ec6009a112a465e15b8fab521a8dcfade272213b941344a156bd39e",
            sealed.toHex(),
        )
    }

    @Test
    fun anEmptyMessageIsOnlyItsTag() {
        assertEquals("48317b1d19db4290655946a2a2353d34", Sealer(keys).seal(ByteArray(0)).toHex())
    }

    @Test
    fun opensWhatWasSealedInOrder() {
        val sealer = Sealer(keys)
        val opener = Opener(keys)
        val plains = listOf("one".encodeToByteArray(), ByteArray(0), ByteArray(300) { it.toByte() })
        val sealed = plains.map { sealer.seal(it) }
        sealed.forEachIndexed { i, s -> assertContentEquals(plains[i], opener.open(s)) }
    }

    @Test
    fun aChangedByteDoesNotOpen() {
        val plain = "hello there".encodeToByteArray()
        val sealed = Sealer(keys).seal(plain)
        val opener = Opener(keys)
        for (i in sealed.indices) {
            val changed = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(opener.open(changed), "byte $i")
        }
        assertContentEquals(plain, opener.open(sealed))
    }

    @Test
    fun aReplayedOrSkippedMessageDoesNotOpen() {
        val sealer = Sealer(keys)
        val first = sealer.seal("a".encodeToByteArray())
        val second = sealer.seal("b".encodeToByteArray())
        val opener = Opener(keys)
        assertNull(opener.open(second))
        assertNotNull(opener.open(first))
        assertNull(opener.open(first))
        assertNotNull(opener.open(second))
    }

    @Test
    fun shorterThanATagDoesNotOpen() {
        assertNull(Opener(keys).open(ByteArray(SEAL_TAG_BYTES - 1)))
    }
}
