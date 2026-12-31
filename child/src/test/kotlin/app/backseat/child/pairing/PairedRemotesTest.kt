package app.backseat.child.pairing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairedRemotesTest {

    private val dad = PairedRemote("0123456789abcdef", "iPhone", 1_700_000_000_000, ByteArray(32) { it.toByte() })
    private val mum = PairedRemote("fedcba9876543210", "Android phone", 1_700_000_100_000, ByteArray(32) { (255 - it).toByte() })

    @Test fun aListRoundTrips() {
        val back = PairedRemotes.decode(PairedRemotes.encode(listOf(dad, mum)))
        assertEquals(2, back.size)
        listOf(dad, mum).zip(back).forEach { (sent, read) ->
            assertEquals(sent.id, read.id)
            assertEquals(sent.name, read.name)
            assertEquals(sent.addedAtMs, read.addedAtMs)
            assertArrayEquals(sent.key, read.key)
        }
    }

    @Test fun aBrokenEntryIsSkipped() {
        val good = PairedRemotes.encode(listOf(dad)).removePrefix("[").removeSuffix("]")
        val text = "[" + listOf(
            good,
            """{"id":"fedcba9876543210","name":"x","addedAtMs":1,"key":"not hex"}""",
            """{"id":"fedcba9876543210","name":"x","addedAtMs":1,"key":"00ff"}""",
            """{"id":"NOT-AN-ID","name":"x","addedAtMs":1,"key":"${"00".repeat(32)}"}""",
            """{"id":"fedcba9876543210","addedAtMs":1,"key":"${"00".repeat(32)}"}""",
            """{"id":"fedcba9876543210","name":"x","key":"${"00".repeat(32)}"}""",
            "42",
        ).joinToString(",") + "]"
        val read = PairedRemotes.decode(text)
        assertEquals(listOf(dad.id), read.map { it.id })
        assertArrayEquals(dad.key, read.single().key)
    }

    @Test fun nothingReadableGivesAnEmptyList() {
        listOf(null, "", "garbage", "{}", "[", "\"text\"").forEach {
            assertTrue("decode($it)", PairedRemotes.decode(it).isEmpty())
        }
    }
}
