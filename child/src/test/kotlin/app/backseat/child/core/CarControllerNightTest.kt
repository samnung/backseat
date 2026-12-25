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
import org.junit.Assert.assertTrue
import org.junit.Test

/** Seeing a sleeping child in the dark: the light on the screen during Sleep, and the camera's night setting. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerNightTest {

    private val engine = FakeEngine()
    private val store = FakeStore().apply { pin = "1234" }
    private val camera = FakeCamera()

    private suspend fun TestScope.controller(): CarController {
        val controller = CarController(engine, FakeDevice(), store, FakeSource(), camera, backgroundScope)
        controller.refreshLibrary()
        runCurrent()
        return controller
    }

    private fun TestScope.remote(controller: CarController, vararg commands: Command) {
        commands.forEach { controller.handle(it, Source.Remote) }
        runCurrent()
    }

    /** Asleep, at brightness 6 before, with one remote watching the camera. */
    private suspend fun TestScope.watchedSleep(): CarController {
        val controller = controller()
        remote(controller, Command.PlayVideo("a"), Command.BrightnessStep(-4), Command.SetSleep(true))
        controller.cameraWatchers.joined()
        runCurrent()
        return controller
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private fun TestScope.wakesOf(controller: CarController): List<Unit> {
        val wakes = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.wakeRequests.collect { wakes += it } }
        return wakes
    }

    private val CarController.now: PlayerState get() = state.value

    // --- The light ---

    @Test fun sleepStartsBlack() = runTest {
        val controller = watchedSleep()
        assertEquals(0, controller.now.brightness)
        assertEquals(0, controller.sleepLight.value)
    }

    @Test fun lightKeysLightTheScreenWithoutLeavingSleep() = runTest {
        val controller = watchedSleep()
        remote(controller, Command.BrightnessStep(1), Command.BrightnessStep(1))
        assertEquals(2, controller.sleepLight.value)
        assertEquals(2, controller.now.brightness) // the remote's meter
        assertTrue(controller.now.sleeping)
        assertTrue(controller.now.locked)
        assertFalse(engine.playing)
        remote(controller, Command.BrightnessStep(-5))
        assertEquals(0, controller.sleepLight.value)
        remote(controller, Command.BrightnessStep(99))
        assertEquals(BRIGHTNESS_MAX, controller.sleepLight.value)
    }

    @Test fun theLightIsNeverStoredAndTheBrightnessComesBack() = runTest {
        val controller = watchedSleep()
        remote(controller, Command.BrightnessStep(3))
        assertEquals(6, store.brightness)
        remote(controller, Command.SetSleep(false))
        assertEquals(6, controller.now.brightness)
        assertEquals(0, controller.sleepLight.value)
        remote(controller, Command.SetSleep(true)) // black again, not the last light
        assertEquals(0, controller.now.brightness)
        assertEquals(0, controller.sleepLight.value)
    }

    @Test fun theLightGoesOutWhenNobodyWatchesAndComesBackAsItWas() = runTest {
        val controller = watchedSleep()
        remote(controller, Command.BrightnessStep(3))
        controller.cameraWatchers.left()
        advance(4_999)
        assertEquals(3, controller.sleepLight.value)
        advance(1)
        assertEquals(0, controller.sleepLight.value)
        assertEquals(3, controller.now.brightness) // remembered
        controller.cameraWatchers.joined()
        runCurrent()
        assertEquals(3, controller.sleepLight.value)
    }

    @Test fun theLightComesBackAfterTheCameraWentOffUnwatched() = runTest {
        val controller = watchedSleep()
        remote(controller, Command.BrightnessStep(3))
        controller.cameraWatchers.left()
        advance(60_000)
        assertFalse(controller.now.cameraOn)
        controller.onRemoteConnected() // starts the camera; the remote then opens its picture
        runCurrent()
        assertEquals(0, controller.sleepLight.value)
        controller.cameraWatchers.joined()
        runCurrent()
        assertEquals(3, controller.sleepLight.value)
    }

    @Test fun noLightWithoutThePicture() = runTest {
        val controller = watchedSleep()
        remote(controller, Command.BrightnessStep(3), Command.SetCamera(false))
        assertEquals(0, controller.sleepLight.value)
        remote(controller, Command.SetCamera(true))
        assertEquals(3, controller.sleepLight.value)
    }

    @Test fun aLevelSetUnwatchedWaitsForAWatcher() = runTest {
        val controller = controller()
        remote(controller, Command.SetSleep(true), Command.BrightnessStep(2))
        assertEquals(0, controller.sleepLight.value)
        controller.cameraWatchers.joined()
        runCurrent()
        assertEquals(2, controller.sleepLight.value)
    }

    @Test fun awakeThereIsNoSleepLight() = runTest {
        val controller = controller()
        remote(controller, Command.SetCamera(true), Command.BrightnessStep(-1))
        controller.cameraWatchers.joined()
        runCurrent()
        assertEquals(0, controller.sleepLight.value)
    }

    @Test fun lightingUpWakesTheScreen() = runTest {
        val controller = watchedSleep()
        val wakes = wakesOf(controller)
        remote(controller, Command.BrightnessStep(1))
        assertEquals(1, wakes.size)
        remote(controller, Command.BrightnessStep(1)) // the child may have pressed the power key
        assertEquals(2, wakes.size)
        remote(controller, Command.BrightnessStep(-1))
        assertEquals(2, wakes.size)
        controller.cameraWatchers.left()
        advance(5_000)
        controller.cameraWatchers.joined()
        runCurrent()
        assertEquals(3, wakes.size)
        assertFalse(engine.playing)
    }

    // --- The camera's night setting ---

    @Test fun nightIsSetWhileTheCameraRunsAndRemembered() = runTest {
        val controller = controller()
        remote(controller, Command.SetCamera(true))
        assertEquals(false, camera.night)
        assertFalse(controller.now.night)
        remote(controller, Command.SetNight(true))
        assertEquals(true, camera.night)
        assertEquals(1, camera.starts) // no restart: the picture goes on
        assertTrue(controller.now.night)
        assertTrue(store.night)
        remote(controller, Command.SetNight(false))
        assertEquals(false, camera.night)
        assertFalse(controller.now.night)
        assertFalse(store.night)
    }

    @Test fun nightSetWithTheCameraOffIsUsedByTheNextStart() = runTest {
        val controller = controller()
        remote(controller, Command.SetNight(true))
        assertTrue(controller.now.night)
        remote(controller, Command.SetCamera(true))
        assertEquals(true, camera.night)
    }

    @Test fun nightSurvivesARestart() = runTest {
        store.night = true
        val controller = controller()
        assertTrue(controller.now.night)
        remote(controller, Command.SetSleep(true))
        assertEquals(true, camera.night)
    }

    @Test fun nightIsOfferedOnlyForACameraThatCan() = runTest {
        camera.frontNight = false
        val controller = controller()
        assertFalse(controller.now.nightAvailable)
        remote(controller, Command.SetCamera(true))
        assertFalse(controller.now.nightAvailable)
        remote(controller, Command.SetCamera(false))
        store.useBackCamera = true
        remote(controller, Command.SetCamera(true))
        assertTrue(controller.now.nightAvailable)
    }
}
