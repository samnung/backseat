package app.backseat.child.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerSoundTest {

    @Test fun remotesAreToldWhetherThereIsSoundToHear() = runTest {
        val controller = CarController(FakeEngine(), FakeDevice(), FakeStore(), FakeSource(), FakeCamera(), backgroundScope)
        runCurrent()
        assertFalse(controller.state.value.soundAvailable)
        controller.onSoundAvailable(true)
        runCurrent()
        assertTrue(controller.state.value.soundAvailable)
        controller.onSoundAvailable(false)
        runCurrent()
        assertFalse(controller.state.value.soundAvailable)
    }
}
