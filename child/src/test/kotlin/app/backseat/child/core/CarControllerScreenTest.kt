package app.backseat.child.core

import app.backseat.protocol.Command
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

/** The phone's screen turning off and on (the power key) while a video plays. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerScreenTest {

    /** The engine of the controller made last by [playing]. */
    private lateinit var engine: FakeEngine
    private val store = FakeStore().apply { pin = "1234" }

    private suspend fun TestScope.playing(locked: Boolean): CarController {
        engine = FakeEngine()
        val controller = CarController(engine, FakeDevice(), store, FakeSource(), FakeCamera(), backgroundScope)
        controller.refreshLibrary()
        remote(controller, Command.PlayVideo("a"), Command.SetLock(locked))
        assertTrue(controller.state.value.playing)
        assertEquals(locked, controller.state.value.locked)
        return controller
    }

    private fun TestScope.remote(controller: CarController, vararg commands: Command) {
        commands.forEach { controller.handle(it, Source.Remote) }
        runCurrent()
    }

    private fun TestScope.screen(controller: CarController, on: Boolean) {
        controller.onScreenChanged(on)
        runCurrent()
    }

    private fun TestScope.wakesOf(controller: CarController): List<Unit> {
        val wakes = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.wakeRequests.collect { wakes += it } }
        return wakes
    }

    @Test fun screenOffPausesAndSavesThePosition() = runTest {
        for (locked in listOf(false, true)) {
            val controller = playing(locked)
            engine.positionMs = 12_345
            screen(controller, on = false)
            assertFalse(engine.playing)
            assertFalse(controller.state.value.playing)
            assertEquals("a", controller.state.value.videoId)
            assertEquals(12_345L, store.position("a"))
        }
    }

    @Test fun screenOnPlaysAgainWhileLocked() = runTest {
        val controller = playing(locked = true)
        screen(controller, on = false)
        screen(controller, on = true)
        assertTrue(engine.playing)
        assertEquals(1, engine.loadCount) // the same video, not loaded again
    }

    @Test fun screenOnStaysPausedWhileUnlocked() = runTest {
        val controller = playing(locked = false)
        screen(controller, on = false)
        screen(controller, on = true)
        assertFalse(engine.playing)
        // It is over: a lock later does not bring it back either.
        remote(controller, Command.SetLock(true))
        screen(controller, on = false)
        screen(controller, on = true)
        assertFalse(engine.playing)
    }

    @Test fun lockedWhileTheScreenIsOffPlaysAgain() = runTest {
        val controller = playing(locked = false)
        screen(controller, on = false)
        remote(controller, Command.SetLock(true))
        screen(controller, on = true)
        assertTrue(engine.playing)
    }

    @Test fun aVideoPausedByARemoteStaysPaused() = runTest {
        val controller = playing(locked = true)
        remote(controller, Command.Pause)
        screen(controller, on = false)
        screen(controller, on = true)
        assertFalse(engine.playing)
    }

    @Test fun aRemotesPauseWhileTheScreenIsOffWins() = runTest {
        val controller = playing(locked = true)
        screen(controller, on = false)
        remote(controller, Command.Pause)
        screen(controller, on = true)
        assertFalse(engine.playing)
    }

    @Test fun stopWhileTheScreenIsOffWins() = runTest {
        val controller = playing(locked = true)
        screen(controller, on = false)
        remote(controller, Command.Stop)
        screen(controller, on = true)
        assertFalse(engine.playing)
        assertNull(controller.state.value.videoId)
    }

    @Test fun sleepWhileTheScreenIsOffWins() = runTest {
        val controller = playing(locked = true)
        screen(controller, on = false)
        remote(controller, Command.SetSleep(true))
        screen(controller, on = true)
        assertFalse(engine.playing)
        // Nor does it start by itself once Sleep is over.
        remote(controller, Command.SetSleep(false))
        screen(controller, on = false)
        screen(controller, on = true)
        assertFalse(engine.playing)
    }

    @Test fun theLightInSleepWakesTheScreenAndPlaysNothing() = runTest {
        // The power key pressed first, then Sleep, and a parent looks and asks for light: the screen comes
        // on for the light alone, though the phone is locked and the screen was what had paused the video.
        val controller = playing(locked = true)
        screen(controller, on = false)
        remote(controller, Command.SetSleep(true))
        val wakes = wakesOf(controller)
        controller.cameraWatchers.joined()
        runCurrent()
        remote(controller, Command.BrightnessStep(1))
        assertEquals(1, controller.sleepLight.value)
        assertEquals(1, wakes.size)
        screen(controller, on = true)
        assertFalse(engine.playing)
        assertTrue(controller.state.value.sleeping)
        // The key again while it shines: dark, and still nothing plays when the screen is back.
        screen(controller, on = false)
        screen(controller, on = true)
        assertFalse(engine.playing)
    }

    @Test fun playFromARemoteWakesTheScreenAndPlays() = runTest {
        for (command in listOf(Command.Play, Command.TogglePlay)) {
            val controller = playing(locked = true)
            val wakes = wakesOf(controller)
            screen(controller, on = false)
            remote(controller, command)
            assertTrue("$command", engine.playing)
            assertEquals("$command", 1, wakes.size)
            screen(controller, on = true)
            assertTrue("$command", engine.playing)
        }
    }

    @Test fun changingTheVideoWithTheScreenOffWakesIt() = runTest {
        for (command in listOf(Command.Next, Command.Previous)) {
            val controller = playing(locked = true)
            remote(controller, Command.PlayVideo("b"))
            val wakes = wakesOf(controller)
            screen(controller, on = false)
            remote(controller, command)
            assertEquals("$command", 1, wakes.size)
            screen(controller, on = true)
            assertTrue("$command", engine.playing)
        }
    }

    @Test fun changingTheVideoWithTheScreenOnAsksForNothing() = runTest {
        val controller = playing(locked = true)
        val wakes = wakesOf(controller)
        remote(controller, Command.Next)
        assertTrue(wakes.isEmpty())
    }

    @Test fun nothingPlaysWhenNothingWasPlaying() = runTest {
        val controller = playing(locked = true)
        remote(controller, Command.Stop)
        screen(controller, on = false)
        screen(controller, on = true)
        assertFalse(engine.playing)
    }
}
