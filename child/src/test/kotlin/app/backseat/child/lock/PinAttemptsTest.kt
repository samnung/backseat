package app.backseat.child.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinAttemptsTest {

    private var now = 1_000_000L
    private val attempts = PinAttempts(clock = { now })

    private fun wrong(times: Int): List<Boolean> = List(times) { attempts.wrong() }

    @Test fun fiveWrongInARowCloseThePadAndStartTheCoolDown() {
        assertTrue(attempts.canOpen())
        assertTrue(wrong(4).none { it })
        assertTrue(attempts.canOpen())
        assertTrue(attempts.wrong())
        assertFalse(attempts.canOpen())
        now += PIN_COOL_DOWN_MS - 1
        assertFalse(attempts.canOpen())
        now += 1
        assertTrue(attempts.canOpen())
    }

    @Test fun aRightPinStartsTheCountAgain() {
        wrong(4)
        attempts.right()
        assertTrue(wrong(4).none { it })
        assertTrue(attempts.canOpen())
        assertTrue(attempts.wrong())
    }

    @Test fun afterTheCoolDownTheCountStartsAgain() {
        wrong(5)
        now += PIN_COOL_DOWN_MS
        assertTrue(attempts.canOpen())
        assertTrue(wrong(4).none { it })
        assertTrue(attempts.canOpen())
        assertTrue(attempts.wrong())
        assertFalse(attempts.canOpen())
    }

    @Test fun theCoolDownAlwaysEnds() {
        wrong(5)
        // Asking during the cool-down does not extend it.
        repeat(100) {
            now += 100
            attempts.canOpen()
        }
        now = 1_000_000L + PIN_COOL_DOWN_MS
        assertTrue(attempts.canOpen())
    }
}
