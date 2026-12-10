package app.backseat.child.core

import app.backseat.protocol.Command
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerLockTest {

    private val engine = FakeEngine()
    /** Every test starts with [PIN] set, as after setup; the no-PIN tests clear it. */
    private val store = FakeStore().apply { pin = PIN }
    private val device = FakeDevice(volume = 5, volumeMax = 15)

    /** Everything the controller reported through `onError`. */
    private val errors = mutableListOf<Throwable>()

    private suspend fun TestScope.controller(): CarController {
        val controller = CarController(engine, device, store, FakeSource(), FakeCamera(), backgroundScope, onError = { errors += it })
        controller.refreshLibrary()
        runCurrent()
        return controller
    }

    private fun TestScope.send(controller: CarController, from: Source, vararg commands: Command) {
        commands.forEach { controller.handle(it, from) }
        runCurrent()
    }

    private fun TestScope.remote(controller: CarController, vararg commands: Command) =
        send(controller, Source.Remote, *commands)

    private fun TestScope.touch(controller: CarController, vararg commands: Command) =
        send(controller, Source.Touch, *commands)

    /** Plays "a" from 0, then locks from a remote. */
    private suspend fun TestScope.lockedWhilePlayingA(): CarController {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"), Command.SetLock(true))
        assertTrue(controller.state.value.locked)
        return controller
    }

    private fun TestScope.outsideVolume(v: Int) {
        device.emitVolume(v)
        runCurrent()
    }

    // --- Locking ---

    @Test fun remoteCanLockAndItPersists() = runTest {
        val controller = controller()
        assertFalse(controller.state.value.locked)
        remote(controller, Command.SetLock(true))
        assertTrue(controller.state.value.locked)
        assertTrue(store.locked)
        remote(controller, Command.SetLock(false))
        assertFalse(controller.state.value.locked)
        assertFalse(store.locked)
        assertTrue(errors.isEmpty())
    }

    @Test fun startsLockedAfterRestart() = runTest {
        store.locked = true
        val controller = controller()
        assertTrue(controller.state.value.locked)
        touch(controller, Command.PlayVideo("a"))
        assertNull(controller.state.value.videoId)
    }

    @Test fun startsUnlockedWhenTheStoreSaysSo() = runTest {
        val controller = controller()
        assertFalse(controller.state.value.locked)
    }

    @Test fun lockingToTheSameValueWritesNothing() = runTest {
        val controller = controller()
        val writes = store.lockedWrites
        val before = controller.state.value
        remote(controller, Command.SetLock(false))
        assertEquals(writes, store.lockedWrites)
        assertEquals(before, controller.state.value)
        remote(controller, Command.SetLock(true))
        assertEquals(writes + 1, store.lockedWrites)
        val locked = controller.state.value
        remote(controller, Command.SetLock(true))
        assertEquals(writes + 1, store.lockedWrites)
        assertEquals(locked, controller.state.value)
    }

    @Test fun touchCanNeitherLockNorUnlock() = runTest {
        val controller = controller()
        touch(controller, Command.SetLock(true))
        assertFalse(controller.state.value.locked)
        assertFalse(store.locked)
        remote(controller, Command.SetLock(true))
        val writes = store.lockedWrites
        touch(controller, Command.SetLock(false))
        assertTrue(controller.state.value.locked)
        assertTrue(store.locked)
        assertEquals(writes, store.lockedWrites)
    }

    // --- Touch while locked ---

    @Test fun touchIsIgnoredWhileLocked() = runTest {
        val controller = lockedWhilePlayingA()
        touch(controller, Command.Pause, Command.PlayVideo("b"))
        assertEquals("a", controller.state.value.videoId)
        assertTrue(controller.state.value.playing)
        assertTrue(engine.playing)
        assertEquals("a-uri" to 0L, engine.loaded)
        assertEquals(1, engine.loadCount)
    }

    @Test fun everyTouchCommandIsIgnoredWhileLocked() = runTest {
        val controller = lockedWhilePlayingA()
        engine.positionMs = 20_000
        val before = controller.state.value
        touch(
            controller,
            Command.Stop, Command.VolumeStep(3), Command.BrightnessStep(-4), Command.TogglePlay, Command.Play,
            Command.Pause, Command.Next, Command.Previous, Command.SeekBy(10_000), Command.SeekTo(1_000),
            Command.PlayVideo("c"), Command.SetSleep(true), Command.SetCamera(true),
        )
        assertEquals(before, controller.state.value)
        assertEquals(5, device.volume)
        assertTrue(device.volumeSets.isEmpty())
        assertTrue(engine.playing)
        assertFalse(engine.stopped)
        assertTrue(engine.seeks.isEmpty())
        assertEquals(1, engine.loadCount)
        assertEquals(0L, store.position("a")) // Stop and Pause would have saved 20 000
    }

    @Test fun touchWorksAgainAfterUnlock() = runTest {
        val controller = lockedWhilePlayingA()
        remote(controller, Command.SetLock(false))
        touch(controller, Command.PlayVideo("b"), Command.VolumeStep(1))
        assertEquals("b", controller.state.value.videoId)
        assertEquals(6, device.volume)
        assertEquals(6, controller.state.value.volume)
    }

    // --- Remote and playback while locked ---

    @Test fun remoteStillWorksWhileLocked() = runTest {
        val controller = lockedWhilePlayingA()
        remote(controller, Command.Pause)
        assertFalse(controller.state.value.playing)
        assertFalse(engine.playing)
        remote(controller, Command.PlayVideo("b"), Command.BrightnessStep(-2), Command.Stop)
        assertNull(controller.state.value.videoId)
        assertTrue(engine.stopped)
        assertEquals(8, controller.state.value.brightness)
        assertTrue(controller.state.value.locked)
    }

    @Test fun playbackMovesOnWhileLocked() = runTest {
        val controller = lockedWhilePlayingA()
        engine.emitEnded()
        runCurrent()
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b-uri" to 0L, engine.loaded)
        assertTrue(controller.state.value.locked)
    }

    // --- Volume while locked ---

    @Test fun outsideVolumeChangeIsUndoneWhileLocked() = runTest {
        val controller = lockedWhilePlayingA()
        outsideVolume(12)
        assertEquals(5, device.volume)
        assertEquals(5, controller.state.value.volume)
    }

    @Test fun volumeUndoDoesNotLoop() = runTest {
        val controller = lockedWhilePlayingA()
        outsideVolume(12)
        assertEquals(listOf(5), device.volumeSets)
        // The undo is itself reported as an outside change, equal to the state's volume.
        outsideVolume(5)
        assertEquals(listOf(5), device.volumeSets)
        assertEquals(5, device.volume)
        assertEquals(5, controller.state.value.volume)
    }

    @Test fun remoteVolumeStepWhileLockedIsKept() = runTest {
        val controller = lockedWhilePlayingA()
        remote(controller, Command.VolumeStep(2))
        assertEquals(7, device.volume)
        assertEquals(7, controller.state.value.volume)
        // The system reports the change the step made; it is not undone.
        outsideVolume(7)
        assertEquals(listOf(7), device.volumeSets)
        assertEquals(7, device.volume)
        assertEquals(7, controller.state.value.volume)
    }

    @Test fun outsideVolumeChangeIsFollowedAgainAfterUnlock() = runTest {
        val controller = lockedWhilePlayingA()
        remote(controller, Command.SetLock(false))
        outsideVolume(12)
        assertEquals(12, device.volume)
        assertEquals(12, controller.state.value.volume)
        assertTrue(device.volumeSets.isEmpty())
    }

    // --- PIN ---

    @Test fun pinUnlocks() = runTest {
        store.pin = "1234"
        val controller = lockedWhilePlayingA()
        assertFalse(controller.unlockWithPin("0000"))
        assertTrue(controller.state.value.locked)
        assertTrue(store.locked)
        assertTrue(controller.unlockWithPin("1234"))
        assertFalse(controller.state.value.locked)
        assertFalse(store.locked)
        // Unlocking does not touch playback.
        assertEquals("a", controller.state.value.videoId)
        assertTrue(engine.playing)
        assertEquals(1, engine.loadCount)
    }

    @Test fun pinOfTheWrongLengthNeverMatches() = runTest {
        store.pin = "1234"
        val controller = controller()
        listOf("", "1", "123", "12345", "1234 ", "01234").forEach {
            assertFalse(it, controller.checkPin(it))
        }
        assertTrue(controller.checkPin("1234"))
    }

    @Test fun pinMustBeFourDigitsAndNotAllTheSame() = runTest {
        val controller = controller()
        val writes = store.pinWrites
        listOf("0000", "7777", "123", "12345", "12a4", "", "١٢٣٤").forEach { // Arabic-Indic digits are not 0-9
            assertFalse(it, controller.setPin(it))
        }
        assertEquals(writes, store.pinWrites)
        assertEquals(PIN, store.pin)
        assertTrue(controller.checkPin(PIN))
        assertTrue(controller.setPin("1211"))
        assertEquals("1211", store.pin)
        assertTrue(controller.checkPin("1211"))
        assertFalse(controller.checkPin(PIN))
    }

    @Test fun refusedPinsAreRefusedWithNoPinSetToo() = runTest {
        store.pin = null
        val controller = controller()
        (0..9).forEach { d -> assertFalse(controller.setPin("$d$d$d$d")) }
        assertNull(store.pin)
    }

    @Test fun setPinWorksWithNoPinSet() = runTest {
        store.pin = null
        val controller = controller()
        assertTrue(controller.setPin("4321"))
        assertEquals("4321", store.pin)
        assertTrue(controller.checkPin("4321"))
    }

    // --- No PIN set ---

    @Test fun withNoPinNoPinMatches() = runTest {
        store.pin = null
        val controller = controller()
        listOf("0000", "1234", "", "null").forEach {
            assertFalse(it, controller.checkPin(it))
            assertFalse(it, controller.unlockWithPin(it))
        }
    }

    @Test fun withNoPinNobodyCanLock() = runTest {
        store.pin = null
        val controller = controller()
        val writes = store.lockedWrites
        remote(controller, Command.SetLock(true))
        touch(controller, Command.SetLock(true))
        assertFalse(controller.state.value.locked)
        assertFalse(store.locked)
        assertEquals(writes, store.lockedWrites)
        // Once a PIN is set, a remote can lock.
        assertTrue(controller.setPin("4321"))
        remote(controller, Command.SetLock(true))
        assertTrue(controller.state.value.locked)
        assertTrue(store.locked)
    }

    @Test fun savedLockWithNoPinStartsUnlockedAndIsCleared() = runTest {
        store.locked = true
        store.pin = null
        val controller = controller()
        assertFalse(controller.state.value.locked)
        assertFalse(store.locked)
        touch(controller, Command.PlayVideo("a"))
        assertEquals("a", controller.state.value.videoId)
    }

    @Test fun unlockWithPinWhenNotLockedOnlyChecks() = runTest {
        store.pin = "1234"
        val controller = controller()
        val writes = store.lockedWrites
        val before = controller.state.value
        assertTrue(controller.unlockWithPin("1234"))
        assertFalse(controller.unlockWithPin("9999"))
        assertEquals(before, controller.state.value)
        assertEquals(writes, store.lockedWrites)
    }

    @Test fun pinCallsWaitForCommandsQueuedBeforeThem() = runTest {
        val controller = controller()
        // Queued, not yet applied, when the unlock is asked for.
        controller.handle(Command.SetLock(true), Source.Remote)
        assertFalse(controller.state.value.locked)
        assertTrue(controller.unlockWithPin(PIN))
        assertFalse(controller.state.value.locked)
        assertFalse(store.locked)
    }

    @Test fun touchIsAcceptedAgainAfterPinUnlock() = runTest {
        val controller = lockedWhilePlayingA()
        assertTrue(controller.unlockWithPin(PIN))
        touch(controller, Command.Pause)
        assertFalse(controller.state.value.playing)
    }

    private companion object {
        const val PIN = "2580"
    }
}
