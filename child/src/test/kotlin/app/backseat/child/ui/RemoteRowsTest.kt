package app.backseat.child.ui

import app.backseat.child.pairing.PairedRemote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRowsTest {
    @Test
    fun `time left is minutes and seconds`() {
        assertEquals(2 to 0, timeLeft(endsAt = 120_000, now = 0))
        assertEquals(0 to 59, timeLeft(endsAt = 120_000, now = 61_500))
        assertEquals(0 to 1, timeLeft(endsAt = 1_000, now = 500))
    }

    @Test
    fun `time left is never negative`() {
        assertEquals(0 to 0, timeLeft(endsAt = 1_000, now = 5_000))
    }

    @Test
    fun `a code is shown in two groups of three`() {
        assertEquals("000 123", groupedCode("000123"))
    }

    private fun remote(id: String) = PairedRemote(id, "iPhone", 0, ByteArray(32))

    @Test
    fun `a remote with a new id was added`() {
        assertTrue(wasAdded(setOf("a"), listOf(remote("a"), remote("b"))))
    }

    @Test
    fun `the same remotes mean none was added`() {
        assertFalse(wasAdded(setOf("a", "b"), listOf(remote("a"), remote("b"))))
    }

    @Test
    fun `a remote removed meanwhile is not an added one`() {
        assertFalse(wasAdded(setOf("a", "b"), listOf(remote("a"))))
    }
}
