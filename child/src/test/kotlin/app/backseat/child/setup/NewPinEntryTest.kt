package app.backseat.child.setup

import app.backseat.child.setup.NewPinEntry.Outcome
import app.backseat.child.setup.NewPinEntry.Step
import org.junit.Assert.assertEquals
import org.junit.Test

class NewPinEntryTest {

    private val entry = NewPinEntry()

    @Test fun startsAtEnter() {
        assertEquals(Step.Enter, entry.step)
    }

    @Test fun sameTwiceIsDone() {
        assertEquals(Outcome.Repeat, entry.entered("2580"))
        assertEquals(Step.Repeat, entry.step)
        assertEquals(Outcome.Done("2580"), entry.entered("2580"))
    }

    @Test fun mismatchStartsAgain() {
        entry.entered("2580")
        assertEquals(Outcome.Mismatch, entry.entered("2581"))
        assertEquals(Step.Enter, entry.step)
        // The first PIN is forgotten: the next entry is a new first one.
        assertEquals(Outcome.Repeat, entry.entered("1357"))
        assertEquals(Outcome.Mismatch, entry.entered("2580"))
        entry.entered("1357")
        assertEquals(Outcome.Done("1357"), entry.entered("1357"))
    }

    @Test fun refusedPinStaysAtEnter() {
        listOf("0000", "7777", "123", "12a4").forEach {
            assertEquals(it, Outcome.Refused, entry.entered(it))
            assertEquals(Step.Enter, entry.step)
        }
        assertEquals(Outcome.Repeat, entry.entered("1211"))
    }
}
