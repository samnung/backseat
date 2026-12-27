package app.backseat.child.core

import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stopping after so many episodes: what uses one up, how it ends, and how a parent goes on. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerEpisodesTest {

    private val engine = FakeEngine()
    private val store = FakeStore().apply { pin = "1234" }
    private lateinit var controller: CarController
    private val state: PlayerState get() = controller.state.value

    /** Folder of a, b, c, d; `other` is in a folder of its own. */
    private suspend fun TestScope.start(vararg commands: Command) {
        val files = listOf(video("a"), video("b"), video("c"), video("d"), video("other", section = "Other"))
        controller = CarController(engine, FakeDevice(), store, FakeSource(files), FakeCamera(), backgroundScope)
        controller.refreshLibrary()
        remote(*commands)
    }

    private fun TestScope.remote(vararg commands: Command) = send(Source.Remote, *commands)
    private fun TestScope.touch(vararg commands: Command) = send(Source.Touch, *commands)
    private fun TestScope.send(from: Source, vararg commands: Command) {
        commands.forEach { controller.handle(it, from) }
        runCurrent()
    }

    private fun TestScope.ends() {
        engine.emit(EngineEvent.Ended("${state.videoId}-uri"))
        runCurrent()
    }

    private fun TestScope.breaks() {
        engine.emit(EngineEvent.Error("${state.videoId}-uri"))
        runCurrent()
    }

    private fun limit(n: Int?) = Command.SetEpisodeLimit(n)

    private fun assertOver() {
        assertTrue(state.episodesOver)
        assertTrue(state.locked)
        assertNull(state.episodesLeft)
        assertNull(state.videoId)
        assertFalse(engine.playing)
    }

    @Test fun theLastOnePlaysToItsEndThenTheNoteAndTheLockCome() = runTest {
        start(Command.PlayVideo("a"), limit(2))
        assertTrue(state.limitsEpisodes)
        assertEquals(2, state.episodesLeft)
        ends()
        assertEquals("b", state.videoId)
        assertEquals(1, state.episodesLeft)
        assertFalse(state.locked)
        ends()
        assertOver()
        assertTrue(store.locked)
    }

    @Test fun withoutALimitItGoesOnAsBefore() = runTest {
        start(Command.PlayVideo("a"), limit(1), limit(null))
        repeat(3) { ends() }
        assertEquals("d", state.videoId)
        assertNull(state.episodesLeft)
        ends()
        assertNull(state.videoId)
        assertFalse(state.episodesOver)
        assertFalse(state.locked)
    }

    @Test fun aChildsOwnChoiceUsesOneUp() = runTest {
        start(Command.PlayVideo("a"), limit(3))
        touch(Command.PlayVideo("other"))
        assertEquals(2, state.episodesLeft)
        touch(Command.Stop, Command.PlayVideo("c"))
        assertEquals(1, state.episodesLeft)
        touch(Command.Next)
        assertOver() // that was the last one
        touch(Command.PlayVideo("a"), Command.Play)
        assertOver()
    }

    @Test fun goingOnWithTheSameOneUsesNothing() = runTest {
        start(Command.PlayVideo("a"), limit(1))
        touch(Command.Pause, Command.Play, Command.Stop)
        assertEquals(1, state.episodesLeft)
        touch(Command.PlayVideo("a"))
        assertEquals("a", state.videoId)
        assertEquals(1, state.episodesLeft)
        assertFalse(state.episodesOver)
    }

    @Test fun aParentsChoiceUsesNothing() = runTest {
        start(Command.PlayVideo("a"), limit(1), Command.PlayVideo("c"), Command.Next, Command.Previous)
        assertEquals("c", state.videoId)
        assertEquals(1, state.episodesLeft)
        ends()
        assertOver()
    }

    @Test fun setBeforeAnythingPlaysTheFirstOneCounts() = runTest {
        start(limit(2))
        touch(Command.PlayVideo("a"))
        assertEquals(2, state.episodesLeft)
        ends()
        assertEquals(1, state.episodesLeft)
        ends()
        assertOver()
    }

    @Test fun aFileThatDoesNotPlayUsesNothing() = runTest {
        start(Command.PlayVideo("a"), limit(2))
        ends()
        breaks() // b
        assertEquals("c", state.videoId)
        assertEquals(1, state.episodesLeft)
        ends()
        assertOver()
    }

    @Test fun theEndOfTheFolderKeepsTheRest() = runTest {
        start(Command.PlayVideo("d"), limit(3))
        ends()
        assertNull(state.videoId)
        assertFalse(state.episodesOver)
        assertEquals(2, state.episodesLeft)
        touch(Command.PlayVideo("a"))
        assertEquals(2, state.episodesLeft)
        remote(Command.PlayVideo("d"), limit(1))
        ends()
        assertOver() // the last one, at the end of its folder too
    }

    @Test fun playGoesOnWithTheNextOneAndTheLockIsAsBefore() = runTest {
        for (lockedBefore in listOf(false, true)) {
            for (command in listOf(Command.Play, Command.TogglePlay, Command.Next)) {
                start(Command.PlayVideo("a"), Command.SetLock(lockedBefore), limit(1))
                ends()
                assertOver()
                val wakes = mutableListOf<Unit>()
                backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.wakeRequests.collect { wakes += it } }
                remote(command)
                assertEquals("$command", "b", state.videoId)
                assertTrue(engine.playing)
                assertFalse(state.episodesOver)
                assertNull(state.episodesLeft)
                assertEquals("$command", lockedBefore, state.locked)
                assertEquals(lockedBefore, store.locked)
                assertEquals("$command", 1, wakes.size)
            }
        }
    }

    @Test fun oneMoreCanBeGivenWithItsOwnLimit() = runTest {
        start(Command.PlayVideo("a"), limit(1))
        ends()
        remote(limit(1))
        assertTrue(state.episodesOver)
        assertEquals(1, state.episodesLeft)
        remote(Command.Play)
        assertEquals("b", state.videoId)
        assertEquals(1, state.episodesLeft)
        ends()
        assertOver()
    }

    @Test fun theOtherWaysOutForAParent() = runTest {
        start(Command.PlayVideo("a"), limit(1))
        ends()
        assertOver()
        remote(Command.PlayVideo("other"))
        assertEquals("other", state.videoId)
        assertFalse(state.episodesOver)
        assertFalse(state.locked)

        remote(limit(1), Command.SetLock(true))
        ends()
        assertOver()
        remote(Command.Stop)
        assertNull(state.videoId)
        assertFalse(state.episodesOver)
        assertTrue(state.locked) // as before

        remote(Command.PlayVideo("a"), limit(1))
        ends()
        assertOver()
        remote(Command.SetLock(false))
        assertFalse(state.episodesOver)
        assertFalse(state.locked)
        assertFalse(store.locked)

        remote(Command.PlayVideo("b"), limit(1))
        ends()
        assertOver()
        remote(Command.Previous)
        assertEquals("b", state.videoId) // the one that was the last
        assertFalse(state.episodesOver)
    }

    @Test fun thePinOnThePhoneEndsItUnlocked() = runTest {
        start(Command.PlayVideo("a"), Command.SetLock(true), limit(1))
        ends()
        assertFalse(controller.unlockWithPin("0000"))
        assertOver()
        assertTrue(controller.unlockWithPin("1234"))
        assertFalse(state.episodesOver)
        assertFalse(state.locked)
    }

    @Test fun sleepOnTopLeavesTheNoteThere() = runTest {
        start(Command.PlayVideo("a"), limit(1))
        ends()
        remote(Command.SetSleep(true))
        assertTrue(state.sleeping && state.episodesOver)
        remote(Command.SetSleep(false))
        assertFalse(state.sleeping)
        assertOver()
        remote(Command.SetSleep(true), Command.Play)
        assertEquals("b", state.videoId)
        assertFalse(state.sleeping || state.episodesOver || state.locked)
    }

    @Test fun theScreenKeyStartsNothing() = runTest {
        start(Command.PlayVideo("a"), limit(1))
        ends()
        controller.onScreenChanged(false)
        controller.onScreenChanged(true)
        runCurrent()
        assertOver()
    }

    @Test fun withoutAPinThereIsNoLimitAndNonsenseIsIgnored() = runTest {
        store.pin = null
        start(Command.PlayVideo("a"), limit(1))
        assertNull(state.episodesLeft)
        ends()
        assertEquals("b", state.videoId)
        store.pin = "1234"
        remote(limit(2), limit(0), limit(-1))
        assertEquals(2, state.episodesLeft)
        touch(limit(null)) // only a parent sets it
        assertEquals(2, state.episodesLeft)
    }
}
