package app.backseat.child.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteRowsTest {
    @Test
    fun `time left is minutes and seconds`() {
        assertEquals(2 to 0, timeLeft(endsAt = 120_000, now = 0))
        assertEquals(0 to 58, timeLeft(endsAt = 120_000, now = 61_500))
    }

    @Test
    fun `time left is never negative`() {
        assertEquals(0 to 0, timeLeft(endsAt = 1_000, now = 5_000))
    }

    @Test
    fun `a code is shown in two groups of three`() {
        assertEquals("000 123", groupedCode("000123"))
    }
}
