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
class CarControllerBatteryTest {

    private val battery = FakeBattery()
    private val store = FakeStore().apply { pin = "1234" }
    private val errors = mutableListOf<Throwable>()

    private suspend fun TestScope.controller(): CarController {
        val controller = CarController(
            FakeEngine(), FakeDevice(), store, FakeSource(), FakeCamera(), backgroundScope,
            onError = { errors += it }, battery = battery,
        )
        controller.refreshLibrary()
        runCurrent()
        return controller
    }

    private fun TestScope.report(percent: Int?, charging: Boolean = false) {
        battery.emit(percent, charging)
        runCurrent()
    }

    @Test fun unknownUntilTheBatteryReports() = runTest {
        val controller = controller()
        assertNull(controller.state.value.batteryPercent)
        assertFalse(controller.state.value.charging)
    }

    @Test fun theLevelAndChargingReachTheState() = runTest {
        val controller = controller()
        report(82)
        assertEquals(82, controller.state.value.batteryPercent)
        assertFalse(controller.state.value.charging)
        report(81, charging = true)
        assertEquals(81, controller.state.value.batteryPercent)
        assertTrue(controller.state.value.charging)
        report(81, charging = false)
        assertFalse(controller.state.value.charging)
        assertTrue(errors.isEmpty())
    }

    @Test fun anUnknownLevelStaysNull() = runTest {
        val controller = controller()
        report(null, charging = true)
        assertNull(controller.state.value.batteryPercent)
        assertTrue(controller.state.value.charging)
        // Known, then unknown again: the state says so rather than keeping an old level.
        report(40)
        report(null)
        assertNull(controller.state.value.batteryPercent)
    }

    @Test fun theBatteryChangesNothingElse() = runTest {
        val controller = controller()
        controller.handle(Command.PlayVideo("a"))
        controller.handle(Command.SetLock(true))
        runCurrent()
        val before = controller.state.value
        report(15, charging = true)
        assertEquals(before.copy(batteryPercent = 15, charging = true), controller.state.value)
    }

    @Test fun theBatteryIsFollowedWhileLockedAndAsleep() = runTest {
        val controller = controller()
        controller.handle(Command.SetSleep(true))
        runCurrent()
        assertTrue(controller.state.value.sleeping)
        report(20)
        assertEquals(20, controller.state.value.batteryPercent)
        assertTrue(controller.state.value.sleeping)
        assertTrue(controller.state.value.locked)
    }

    @Test fun aFailingBatteryIsReportedAndThePlayerCarriesOn() = runTest {
        val broken = object : Battery {
            override val status = kotlinx.coroutines.flow.flow<BatteryStatus> { throw SecurityException("no receiver") }
        }
        val controller = CarController(
            FakeEngine(), FakeDevice(), store, FakeSource(), FakeCamera(), backgroundScope,
            onError = { errors += it }, battery = broken,
        )
        controller.refreshLibrary()
        controller.handle(Command.PlayVideo("a"))
        runCurrent()
        assertEquals("a", controller.state.value.videoId)
        assertNull(controller.state.value.batteryPercent)
        assertEquals(listOf("no receiver"), errors.map { it.message })
    }

    // --- From Android's broadcast ---

    @Test fun theLevelIsAShareOfTheScaleRoundedDown() {
        assertEquals(82, BatteryStatus.of(level = 82, scale = 100, plugged = 0).percent)
        assertEquals(82, BatteryStatus.of(level = 41, scale = 50, plugged = 0).percent)
        assertEquals(33, BatteryStatus.of(level = 1, scale = 3, plugged = 0).percent)
        assertEquals(100, BatteryStatus.of(level = 100, scale = 100, plugged = 0).percent)
        assertEquals(0, BatteryStatus.of(level = 0, scale = 100, plugged = 0).percent)
        assertEquals(100, BatteryStatus.of(level = 120, scale = 100, plugged = 0).percent) // never above 100
    }

    @Test fun aMissingLevelOrScaleIsUnknown() {
        assertNull(BatteryStatus.of(level = -1, scale = 100, plugged = 0).percent)
        assertNull(BatteryStatus.of(level = 50, scale = 0, plugged = 0).percent)
        assertNull(BatteryStatus.of(level = 50, scale = -1, plugged = 0).percent)
    }

    @Test fun chargingMeansPluggedIn() {
        assertFalse(BatteryStatus.of(level = 50, scale = 100, plugged = 0).charging)
        // AC, USB, wireless, dock: any power source.
        for (plugged in listOf(1, 2, 4, 8)) assertTrue(BatteryStatus.of(level = 50, scale = 100, plugged = plugged).charging)
        // Unknown level, still plugged in.
        assertTrue(BatteryStatus.of(level = -1, scale = -1, plugged = 2).charging)
    }
}
