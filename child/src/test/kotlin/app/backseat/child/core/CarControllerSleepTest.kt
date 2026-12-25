package app.backseat.child.core

import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerSleepTest {

    private val engine = FakeEngine()
    /** Every test starts with [PIN] set, as after setup; the no-PIN tests clear it. */
    private val store = FakeStore().apply { pin = PIN }
    private val device = FakeDevice(volume = 5, volumeMax = 15)
    private val camera = FakeCamera()

    /** Everything the controller reported through `onError`. */
    private val errors = mutableListOf<Throwable>()

    private suspend fun TestScope.controller(): CarController {
        val controller = CarController(engine, device, store, FakeSource(), camera, backgroundScope, onError = { errors += it })
        controller.refreshLibrary()
        runCurrent()
        return controller
    }

    private fun TestScope.remote(controller: CarController, vararg commands: Command) {
        commands.forEach { controller.handle(it, Source.Remote) }
        runCurrent()
    }

    private fun TestScope.touch(controller: CarController, vararg commands: Command) {
        commands.forEach { controller.handle(it, Source.Touch) }
        runCurrent()
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** Plays "a" at brightness 6, unlocked, then sleeps from a remote. */
    private suspend fun TestScope.sleepingWhilePlaying(locked: Boolean = false): CarController {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"), Command.BrightnessStep(-4))
        if (locked) remote(controller, Command.SetLock(true))
        assertTrue(controller.state.value.playing)
        assertEquals(6, controller.state.value.brightness)
        remote(controller, Command.SetSleep(true))
        assertTrue(controller.state.value.sleeping)
        return controller
    }

    private val CarController.now: PlayerState get() = state.value

    // --- Into and out of Sleep ---

    @Test fun sleepPausesBlacksOutLocksAndStartsCamera() = runTest {
        val controller = sleepingWhilePlaying()
        val state = controller.now
        assertFalse(state.playing)
        assertFalse(engine.playing)
        assertTrue(state.sleeping)
        assertTrue(state.locked)
        assertEquals(0, state.brightness)
        assertTrue(state.cameraOn)
        assertTrue(camera.running)
        assertEquals(1, camera.starts)
        assertEquals("a", state.videoId) // paused, not stopped
        assertFalse(store.locked) // what a restart comes back to
        assertTrue(errors.isEmpty())
    }

    @Test fun wakeRestoresBrightnessAndLock() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.SetSleep(false))
        val state = controller.now
        assertEquals(6, state.brightness)
        assertFalse(state.locked)
        assertFalse(state.cameraOn)
        assertFalse(camera.running)
        assertFalse(state.sleeping)
        assertFalse(state.playing)
        assertFalse(engine.playing)
        assertEquals("a", state.videoId)
        assertFalse(store.locked)
    }

    @Test fun wakeKeepsLockIfLockedBefore() = runTest {
        val controller = sleepingWhilePlaying(locked = true)
        remote(controller, Command.SetSleep(false))
        assertTrue(controller.now.locked)
        assertTrue(store.locked)
        assertFalse(controller.now.sleeping)
        assertEquals(6, controller.now.brightness)
    }

    @Test fun sleepIsNotRestoredAfterRestart() = runTest {
        sleepingWhilePlaying()
        val restarted = CarController(FakeEngine(), device, store, FakeSource(), FakeCamera(), backgroundScope)
        runCurrent()
        assertFalse(restarted.now.sleeping)
        assertFalse(restarted.now.locked)
        assertFalse(restarted.now.cameraOn)
        // The level from before Sleep, which a remote set; Sleep's black is never remembered.
        assertEquals(6, restarted.now.brightness)
    }

    @Test fun restartAfterSleepKeepsALockFromBefore() = runTest {
        sleepingWhilePlaying(locked = true)
        val restarted = CarController(FakeEngine(), device, store, FakeSource(), FakeCamera(), backgroundScope)
        runCurrent()
        assertFalse(restarted.now.sleeping)
        assertTrue(restarted.now.locked)
    }

    @Test fun sleepIsIgnoredWithoutAPin() = runTest {
        store.pin = null
        val controller = controller()
        remote(controller, Command.PlayVideo("a"))
        val before = controller.now
        remote(controller, Command.SetSleep(true))
        assertEquals(before, controller.now)
        assertTrue(engine.playing)
        assertEquals(0, camera.starts)
    }

    @Test fun sleepTwiceAndWakeWhileAwakeChangeNothing() = runTest {
        val controller = controller()
        remote(controller, Command.BrightnessStep(-4))
        val awake = controller.now
        remote(controller, Command.SetSleep(false))
        assertEquals(awake, controller.now)
        assertEquals(0, camera.stops)

        remote(controller, Command.SetSleep(true))
        val asleep = controller.now
        remote(controller, Command.SetSleep(true))
        assertEquals(asleep, controller.now)
        assertEquals(1, camera.starts)
        // The second SetSleep(true) did not remember brightness 0 and "locked": waking restores the first.
        remote(controller, Command.SetSleep(false))
        assertEquals(6, controller.now.brightness)
        assertFalse(controller.now.locked)
    }

    @Test fun sleepWithNothingLoadedStillBlacksOutAndLocks() = runTest {
        val controller = controller()
        remote(controller, Command.SetSleep(true))
        assertTrue(controller.now.sleeping)
        assertTrue(controller.now.locked)
        assertEquals(0, controller.now.brightness)
        assertNull(controller.now.videoId)
        assertTrue(errors.isEmpty())
    }

    // --- While sleeping ---

    @Test fun touchIgnoredWhileSleeping() = runTest {
        val controller = sleepingWhilePlaying()
        val before = controller.now
        touch(
            controller,
            Command.Play, Command.TogglePlay, Command.PlayVideo("b"), Command.Stop, Command.Next, Command.Previous,
            Command.SeekTo(1_000), Command.SeekBy(10_000), Command.VolumeStep(3), Command.BrightnessStep(4),
            Command.SetSleep(false), Command.SetCamera(false), Command.SetLock(false),
        )
        assertEquals(before, controller.now)
        assertFalse(engine.playing)
        assertTrue(engine.seeks.isEmpty())
        assertTrue(device.volumeSets.isEmpty())
        assertTrue(camera.running)
    }

    @Test fun playFromRemoteLeavesSleep() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.Play)
        val state = controller.now
        assertFalse(state.sleeping)
        assertTrue(state.playing)
        assertEquals(6, state.brightness)
        assertFalse(state.locked)
        assertFalse(state.cameraOn)
        assertFalse(camera.running)
    }

    @Test fun playFromRemoteDuringSleepAsksForTheScreen() = runTest {
        val controller = sleepingWhilePlaying()
        val wakes = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.wakeRequests.collect { wakes += it } }
        remote(controller, Command.Play)
        assertEquals(1, wakes.size)
    }

    @Test fun togglePlayAndPlayVideoFromRemoteLeaveSleepAndPlay() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.TogglePlay)
        assertFalse(controller.now.sleeping)
        assertTrue(controller.now.playing)

        remote(controller, Command.SetSleep(true), Command.PlayVideo("b"))
        assertFalse(controller.now.sleeping)
        assertTrue(controller.now.playing)
        assertEquals("b", controller.now.videoId)
        assertEquals(6, controller.now.brightness)
    }

    @Test fun stopFromRemoteLeavesSleepForTheLibrary() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.Stop)
        val state = controller.now
        assertFalse(state.sleeping)
        assertNull(state.videoId)
        assertEquals(6, state.brightness)
        assertFalse(state.locked)
        assertFalse(state.cameraOn)
    }

    @Test fun nextFromRemoteLeavesSleepAndPlaysTheNextVideo() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.Next)
        assertFalse(controller.now.sleeping)
        assertEquals("b", controller.now.videoId)
        assertTrue(controller.now.playing)
        assertEquals(6, controller.now.brightness)
    }

    @Test fun previousFromRemoteLeavesSleep() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.Previous)
        assertFalse(controller.now.sleeping)
        assertEquals(6, controller.now.brightness)
    }

    @Test fun seeksFromRemoteWorkWhileSleepingAndStayPaused() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.SeekTo(20_000), Command.SeekBy(10_000))
        assertEquals(listOf(20_000L, 30_000L), engine.seeks.toList())
        assertEquals(30_000L, controller.now.positionMs)
        assertTrue(controller.now.sleeping)
        assertFalse(controller.now.playing)
        assertFalse(engine.playing)
    }

    @Test fun pauseFromRemoteKeepsSleep() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.Pause)
        assertTrue(controller.now.sleeping)
        assertFalse(engine.playing)
    }

    @Test fun volumeFromRemoteWorksWhileSleeping() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.VolumeStep(-2))
        assertEquals(3, controller.now.volume)
        assertEquals(3, device.volume)
        assertTrue(controller.now.sleeping)
    }

    @Test fun brightnessFromRemoteWhileSleepingDoesNotChangeWhatWakingRestores() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.BrightnessStep(3)) // the light during Sleep, see CarControllerNightTest
        remote(controller, Command.SetSleep(false))
        assertEquals(6, controller.now.brightness)
    }

    @Test fun lockFromRemoteWhileSleepingChangesWhatWakingRestores() = runTest {
        val controller = sleepingWhilePlaying(locked = false)
        remote(controller, Command.SetLock(true))
        assertTrue(controller.now.locked)
        assertTrue(store.locked)
        remote(controller, Command.SetSleep(false))
        assertTrue(controller.now.locked)
    }

    @Test fun unlockFromRemoteWhileSleepingKeepsTheScreenLockedUntilWaking() = runTest {
        val controller = sleepingWhilePlaying(locked = true)
        remote(controller, Command.SetLock(false))
        assertTrue(controller.now.locked) // still asleep, so still locked
        assertTrue(controller.now.sleeping)
        assertFalse(store.locked)
        touch(controller, Command.Play)
        assertFalse(engine.playing)
        remote(controller, Command.SetSleep(false))
        assertFalse(controller.now.locked)
    }

    @Test fun outsideVolumeChangesAreUndoneWhileSleeping() = runTest {
        val controller = sleepingWhilePlaying()
        device.emitVolume(12)
        runCurrent()
        assertEquals(5, controller.now.volume)
        assertEquals(5, device.volume)
    }

    @Test fun theNextVideoLoadedDuringSleepIsPausedEvenIfTheEngineWasPlaying() = runTest {
        val controller = sleepingWhilePlaying()
        // ExoPlayer keeps playWhenReady across items, and can resume by itself (audio focus coming back).
        engine.play()
        runCurrent()
        engine.emitEnded()
        runCurrent()
        assertEquals("b", controller.now.videoId)
        assertFalse(engine.playing)
        assertFalse(controller.now.playing)
        assertTrue(controller.now.sleeping)
    }

    @Test fun aVideoEndingDuringSleepDoesNotStartTheNextOne() = runTest {
        val controller = sleepingWhilePlaying()
        engine.emitEnded()
        runCurrent()
        assertEquals("b", controller.now.videoId) // the next video is ready
        assertFalse(engine.playing)
        assertFalse(controller.now.playing)
        assertTrue(controller.now.sleeping)
        remote(controller, Command.Play)
        assertTrue(engine.playing)
        assertEquals("b-uri" to 0L, engine.loaded)
    }

    @Test fun aFailingVideoDuringSleepDoesNotStartTheNextOne() = runTest {
        val controller = sleepingWhilePlaying()
        engine.emitError()
        runCurrent()
        assertEquals("b", controller.now.videoId)
        assertFalse(engine.playing)
        assertTrue(controller.now.sleeping)
    }

    // --- The PIN on the phone ---

    @Test fun rightPinLeavesSleepAndUnlocks() = runTest {
        val controller = sleepingWhilePlaying(locked = true)
        assertTrue(controller.unlockWithPin(PIN))
        val state = controller.now
        assertFalse(state.sleeping)
        assertFalse(state.locked)
        assertFalse(store.locked)
        assertEquals(6, state.brightness)
        assertFalse(state.cameraOn)
        assertFalse(camera.running)
        assertFalse(state.playing)
    }

    @Test fun wrongPinChangesNothingWhileSleeping() = runTest {
        val controller = sleepingWhilePlaying()
        val before = controller.now
        assertFalse(controller.unlockWithPin("9999"))
        assertEquals(before, controller.now)
        assertTrue(camera.running)
    }

    // --- The camera ---

    @Test fun cameraStartsWithTheStoredChoiceAndStops() = runTest {
        store.pin = null // the camera does not need a PIN
        store.useBackCamera = true
        val controller = controller()
        remote(controller, Command.PlayVideo("a"))
        val playing = controller.now
        remote(controller, Command.SetCamera(true))
        assertTrue(controller.now.cameraOn)
        assertEquals(true, camera.backCamera)
        assertEquals(playing.copy(cameraOn = true), controller.now) // nothing else changes
        assertTrue(engine.playing)

        store.useBackCamera = false // read again on the next start
        remote(controller, Command.SetCamera(false))
        assertFalse(controller.now.cameraOn)
        assertFalse(camera.running)
        remote(controller, Command.SetCamera(true))
        assertEquals(false, camera.backCamera)
        assertTrue(engine.playing)
    }

    @Test fun cameraCommandsToTheSameValueDoNothing() = runTest {
        val controller = controller()
        remote(controller, Command.SetCamera(false))
        assertEquals(0, camera.stops)
        remote(controller, Command.SetCamera(true), Command.SetCamera(true))
        assertEquals(1, camera.starts)
    }

    @Test fun cameraThatCannotStartStaysOffAndPlaybackGoesOn() = runTest {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"))
        val before = controller.now
        camera.failNextStart = true
        remote(controller, Command.SetCamera(true))
        assertEquals(before, controller.now)
        assertFalse(controller.now.cameraOn)
        assertTrue(engine.playing)
        assertTrue(errors.isEmpty()) // the feed has logged why; it is not a player error
        advance(60_000) // and no idle timer runs for a camera that is off
        assertEquals(0, camera.stops)
    }

    @Test fun cameraFailingLaterTurnsItOff() = runTest {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"), Command.SetCamera(true))
        val stopsBefore = camera.stops
        camera.fail()
        runCurrent()
        assertFalse(controller.now.cameraOn)
        assertTrue(engine.playing)
        assertEquals(stopsBefore + 1, camera.stops) // stopped for sure, so state and feed agree
        remote(controller, Command.SetCamera(true)) // and it can be tried again
        assertTrue(controller.now.cameraOn)
    }

    @Test fun failureWhileTheCameraIsOffChangesNothing() = runTest {
        val controller = controller()
        val before = controller.now
        camera.fail()
        runCurrent()
        assertEquals(before, controller.now)
    }

    @Test fun sleepWithoutACameraStillPausesBlacksOutAndLocks() = runTest {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"))
        camera.failNextStart = true
        remote(controller, Command.SetSleep(true))
        val state = controller.now
        assertTrue(state.sleeping)
        assertTrue(state.locked)
        assertEquals(0, state.brightness)
        assertFalse(state.playing)
        assertFalse(state.cameraOn)
        remote(controller, Command.SetSleep(false))
        assertFalse(controller.now.sleeping)
        assertFalse(controller.now.locked)
    }

    @Test fun cameraIdleForThirtySecondsTurnsOff() = runTest {
        val controller = controller()
        remote(controller, Command.SetCamera(true))
        advance(29_999)
        assertTrue(controller.now.cameraOn)
        advance(1)
        assertFalse(controller.now.cameraOn)
        assertFalse(camera.running)
    }

    @Test fun watchedCameraStaysOn() = runTest {
        val controller = controller()
        controller.cameraWatchers.joined()
        remote(controller, Command.SetCamera(true))
        advance(120_000)
        assertTrue(controller.now.cameraOn)
        controller.cameraWatchers.left()
        advance(30_000)
        assertFalse(controller.now.cameraOn)
    }

    @Test fun idleCameraTurnsOffDuringSleepButSleepStays() = runTest {
        val controller = sleepingWhilePlaying()
        advance(30_000)
        assertFalse(controller.now.cameraOn)
        assertTrue(controller.now.sleeping)
        assertTrue(controller.now.locked)
        assertEquals(0, controller.now.brightness)
        assertFalse(engine.playing)
    }

    @Test fun remoteCanTurnTheCameraOffDuringSleep() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.SetCamera(false))
        assertFalse(controller.now.cameraOn)
        assertFalse(camera.running)
        assertTrue(controller.now.sleeping)
        assertEquals(0, controller.now.brightness)
    }

    @Test fun reconnectDuringSleepRestartsCamera() = runTest {
        val controller = sleepingWhilePlaying()
        remote(controller, Command.SetCamera(false))
        controller.onRemoteConnected()
        runCurrent()
        assertTrue(controller.now.cameraOn)
        assertTrue(camera.running)
        assertEquals(2, camera.starts)
        assertFalse(engine.playing)
    }

    @Test fun reconnectAfterTheIdleTimeoutDuringSleepRestartsCamera() = runTest {
        val controller = sleepingWhilePlaying()
        advance(40_000)
        assertFalse(controller.now.cameraOn)
        controller.onRemoteConnected()
        runCurrent()
        assertTrue(controller.now.cameraOn)
        // The restarted camera has its own 30 s.
        advance(29_999)
        assertTrue(controller.now.cameraOn)
    }

    @Test fun reconnectWhenAwakeLeavesCameraOff() = runTest {
        val controller = controller()
        controller.onRemoteConnected()
        runCurrent()
        assertFalse(controller.now.cameraOn)
        assertEquals(0, camera.starts)
    }

    @Test fun reconnectWithTheCameraOnStartsNothingMore() = runTest {
        val controller = sleepingWhilePlaying()
        controller.onRemoteConnected()
        runCurrent()
        assertEquals(1, camera.starts)
    }

    // --- A camera start that throws something unexpected ---

    @Test fun unexpectedCameraStartErrorIsReportedOnceAndPlaybackGoesOn() = runTest {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"))
        val before = controller.now
        val boom = IllegalStateException("CameraX surprise")
        camera.nextStartError = boom
        remote(controller, Command.SetCamera(true))
        assertEquals(before, controller.now) // cameraOn still false, the video untouched
        assertTrue(engine.playing)
        assertFalse(camera.running)
        assertEquals(1, camera.stops) // the feed is left stopped
        assertEquals(listOf<Throwable>(boom), errors)
        advance(60_000) // no idle timer for a camera that is off
        assertEquals(1, camera.stops)
        assertEquals(listOf<Throwable>(boom), errors)
    }

    @Test fun unexpectedCameraStartErrorDuringSleepStillSleeps() = runTest {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"), Command.BrightnessStep(-4))
        val boom = IllegalStateException("CameraX surprise")
        camera.nextStartError = boom
        remote(controller, Command.SetSleep(true))
        val state = controller.now
        assertTrue(state.sleeping)
        assertFalse(state.playing)
        assertFalse(engine.playing)
        assertTrue(state.locked)
        assertEquals(0, state.brightness)
        assertFalse(state.cameraOn)
        assertFalse(camera.running)
        assertEquals(listOf<Throwable>(boom), errors)
        remote(controller, Command.SetSleep(false))
        assertEquals(6, controller.now.brightness)
        assertFalse(controller.now.locked)
    }

    // --- Waking the screen ---

    /** Collects every wake request of [controller] from now on. */
    private fun TestScope.wakesOf(controller: CarController): MutableList<Unit> {
        val wakes = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.wakeRequests.collect { wakes += it } }
        return wakes
    }

    @Test fun everyRemoteCommandThatLeavesSleepWakesTheScreenOnce() = runTest {
        val leaving = listOf(
            Command.SetSleep(false), Command.Play, Command.TogglePlay, Command.PlayVideo("b"),
            Command.Next, Command.Previous, Command.Stop,
        )
        for (command in leaving) {
            val controller = controller()
            remote(controller, Command.PlayVideo("a"), Command.SetSleep(true))
            val wakes = wakesOf(controller)
            remote(controller, command)
            assertFalse("$command", controller.now.sleeping)
            assertEquals("$command", 1, wakes.size)
        }
    }

    @Test fun enteringSleepAndWhatHappensDuringItNeverWakeTheScreen() = runTest {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"))
        val wakes = wakesOf(controller)
        remote(controller, Command.SetSleep(true))
        remote(controller, Command.SetSleep(true), Command.SetCamera(false), Command.SetCamera(true), Command.SeekTo(5_000))
        advance(40_000) // the idle timer turns the camera off
        assertFalse(controller.now.cameraOn)
        controller.onRemoteConnected()
        runCurrent()
        assertTrue(controller.now.cameraOn)
        camera.fail()
        runCurrent()
        engine.emitEnded()
        runCurrent()
        assertTrue(controller.now.sleeping)
        assertTrue(wakes.isEmpty())
    }

    @Test fun leavingSleepByThePinDoesNotAskForTheScreen() = runTest {
        val controller = sleepingWhilePlaying()
        val wakes = wakesOf(controller)
        assertTrue(controller.unlockWithPin(PIN))
        assertFalse(controller.now.sleeping)
        assertTrue(wakes.isEmpty())
    }

    @Test fun commandsThatDoNotPlayWakeNothingWhileAwake() = runTest {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"))
        val wakes = wakesOf(controller)
        remote(controller, Command.SetSleep(false), Command.Next, Command.Previous, Command.Stop)
        assertTrue(wakes.isEmpty())
    }

    private companion object {
        const val PIN = "1234"
    }
}
