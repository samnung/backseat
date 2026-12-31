package app.backseat.child.power

import app.backseat.child.pairing.PairingMode
import app.backseat.protocol.NasStatus
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class StayAwakeTest {
    /** Every change, in order: taken and let go must alternate. */
    private val holds = mutableListOf<Boolean>()
    private val held get() = holds.lastOrNull() == true

    private fun TestScope.stayAwake() = StayAwake(backgroundScope, { testScheduler.currentTime }) { holds += it }
    private fun TestScope.pass(time: Duration) { advanceTimeBy(time); runCurrent() }

    @Test fun itHoldsFromTheStartAndLetsGoAfterTenQuietMinutes() = runTest {
        stayAwake()
        assertEquals(listOf(true), holds)
        pass(10.minutes - 1.seconds)
        assertTrue(held)
        pass(1.seconds)
        assertEquals(listOf(true, false), holds)
        pass(24.hours)
        assertEquals("nothing takes it by itself", listOf(true, false), holds)
    }

    @Test fun whileSomethingGoesOnItHoldsAndForTenMinutesAfter() = runTest {
        val awake = stayAwake()
        awake.now(busy = true, sleeping = false)
        pass(20.hours)
        assertTrue(held)
        awake.now(busy = false, sleeping = false)
        pass(9.minutes)
        assertTrue(held)
        pass(1.minutes)
        assertEquals(listOf(true, false), holds)
    }

    @Test fun aConnectionTakesItAtOnce() = runTest {
        val awake = stayAwake()
        pass(1.hours)
        assertFalse(held)
        awake.touch()
        assertTrue("before anything else runs", held)
        pass(9.minutes)
        awake.touch()
        pass(9.minutes)
        assertTrue("ten minutes from the last one", held)
        pass(1.minutes)
        assertEquals(listOf(true, false, true, false), holds)
    }

    @Test fun somethingStartingWhileThePhoneSleepsTakesItAtOnce() = runTest {
        val awake = stayAwake()
        pass(1.hours)
        awake.now(busy = true, sleeping = false)
        assertTrue(held)
    }

    @Test fun sleepHoldsForFourHoursAfterTheLastRemote() = runTest {
        val awake = stayAwake()
        awake.now(busy = true, sleeping = true)
        pass(5.hours)
        awake.now(busy = false, sleeping = true)
        pass(4.hours - 1.seconds)
        assertTrue(held)
        pass(1.seconds)
        assertEquals(listOf(true, false), holds)
    }

    @Test fun sleepSetWithNothingElseGoingOnHoldsForFourHoursToo() = runTest {
        val awake = stayAwake()
        pass(9.minutes)
        awake.now(busy = false, sleeping = true)
        pass(4.hours - 1.seconds)
        assertTrue(held)
        pass(1.seconds)
        assertFalse(held)
    }

    @Test fun aStrangerOnTheNetworkDoesNotMakeSleepLonger() = runTest {
        val awake = stayAwake()
        awake.now(busy = false, sleeping = true)
        pass(3.hours)
        awake.touch()
        pass(1.hours)
        assertFalse(held)
        awake.touch()
        assertTrue(held)
        pass(10.minutes)
        assertFalse(held)
    }

    @Test fun aRemoteThatComesBackStartsTheFourHoursAgain() = runTest {
        val awake = stayAwake()
        awake.now(busy = false, sleeping = true)
        pass(6.hours)
        assertFalse(held)
        awake.now(busy = true, sleeping = true)
        pass(1.minutes)
        awake.now(busy = false, sleeping = true)
        pass(3.hours)
        assertTrue(held)
    }

    @Test fun theEndOfSleepEndsItsHours() = runTest {
        val awake = stayAwake()
        awake.now(busy = false, sleeping = true)
        pass(1.hours)
        awake.now(busy = false, sleeping = false)
        pass(1.seconds)
        assertFalse("nothing went on for ten minutes", held)
    }

    @Test fun whatThePlayerDoesByItselfHoldsButDoesNotMakeSleepLonger() = runTest {
        val awake = stayAwake()
        awake.now(busy = false, sleeping = true)
        pass(3.hours + 55.minutes)
        awake.now(busy = false, sleeping = true, atWork = true)
        pass(1.hours)
        assertTrue("while it works", held)
        awake.now(busy = false, sleeping = true, atWork = false)
        pass(9.minutes)
        assertTrue(held)
        pass(1.minutes)
        assertFalse(held)
    }

    @Test fun closedItLetsGoForGood() = runTest {
        val awake = stayAwake()
        awake.close()
        assertFalse(held)
        awake.touch()
        awake.now(busy = true, sleeping = false)
        awake.close()
        assertEquals(listOf(true, false), holds)
    }

    private fun busyWith(
        saveBattery: Boolean = true, screenOn: Boolean = false, player: PlayerState = PlayerState(), wifi: Int = 0, bluetooth: Int = 0,
        pairing: PairingMode = PairingMode.Closed,
    ) = runBlocking { busy(flowOf(saveBattery), flowOf(screenOn), flowOf(player), flowOf(wifi), flowOf(bluetooth), flowOf(pairing)).first() }

    @Test fun eachReasonAloneKeepsThePhoneAwake() {
        assertFalse("a parked phone", busyWith())
        assertFalse("Sleep has its own rule", busyWith(player = PlayerState(sleeping = true)))
        assertTrue("the switch is off", busyWith(saveBattery = false))
        assertTrue(busyWith(screenOn = true))
        assertTrue(busyWith(player = PlayerState(playing = true)))
        assertTrue(busyWith(player = PlayerState(charging = true)))
        assertTrue("a remote over Wi-Fi", busyWith(wifi = 1))
        assertTrue("a remote over Bluetooth", busyWith(bluetooth = 1))
        assertTrue(busyWith(pairing = PairingMode.Open("123456", 0, false)))
    }

    @Test fun theNasKeepsThePhoneAwakeOnlyWhileItIsBeingUsed() {
        assertFalse(NasStatus(address = "nas").keepsAwake)
        assertTrue(NasStatus(looking = true).keepsAwake)
        assertTrue(NasStatus(fetching = "Krtek").keepsAwake)
    }
}
