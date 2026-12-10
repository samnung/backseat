package app.backseat.child.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryStateTest {

    private class Recorder : DiscoveryState.Actions {
        val calls = mutableListOf<String>()
        var retries = 0
        var unregisterThrows = false
        override fun register(id: Int) {
            calls += "register $id"
        }

        override fun unregister(id: Int) {
            calls += "unregister $id"
            if (unregisterThrows) throw IllegalArgumentException("not registered")
        }

        override fun retryLater() {
            retries++
        }
    }

    private val actions = Recorder()
    private val state = DiscoveryState(actions)

    @Test fun registersWhenWifiComesUpAndUnregistersWhenItGoes() {
        state.start()
        assertTrue(actions.calls.isEmpty())
        state.wifiAvailable("A")
        state.wifiLost("A")
        assertEquals(listOf("register 0", "unregister 0"), actions.calls)
        state.released(0)
        assertEquals(2, actions.calls.size) // nothing wanted, nothing registered
    }

    @Test fun newNetworkReportedBeforeTheOldOneIsLostKeepsTheServiceAdvertised() {
        state.start()
        state.wifiAvailable("A")
        state.wifiAvailable("B") // make-before-break
        state.wifiLost("A")
        assertEquals(listOf("register 0"), actions.calls) // still registered, never unregistered
        state.wifiLost("B")
        assertEquals(listOf("register 0", "unregister 0"), actions.calls)
    }

    @Test fun registrationFailingWhileUnregisteringDoesNotBlockTheNextRegistration() {
        state.start()
        state.wifiAvailable("A")
        state.wifiLost("A") // unregistration asked for while the registration is still pending
        state.failed(0) // ... and it fails instead of being unregistered
        assertEquals(1, actions.retries)
        state.wifiAvailable("B")
        assertEquals(listOf("register 0", "unregister 0", "register 1"), actions.calls)
        state.stop()
        assertEquals("unregister 1", actions.calls.last()) // stop() still unregisters it
    }

    @Test fun nextRegistrationWaitsForTheOldOneToBeReleased() {
        state.start()
        state.wifiAvailable("A")
        state.wifiLost("A")
        state.wifiAvailable("B") // while "unregister 0" is in flight
        assertEquals(listOf("register 0", "unregister 0"), actions.calls)
        state.released(0)
        assertEquals(listOf("register 0", "unregister 0", "register 1"), actions.calls)
    }

    @Test fun unregisterOfARegistrationThatNeverCompletedIsForgotten() {
        actions.unregisterThrows = true
        state.start()
        state.wifiAvailable("A")
        state.wifiLost("A")
        state.wifiAvailable("B")
        assertEquals(listOf("register 0", "unregister 0", "register 1"), actions.calls)
    }

    @Test fun stoppingUnregistersAndIgnoresLaterNetworkNews() {
        state.start()
        state.wifiAvailable("A")
        state.stop()
        state.released(0)
        state.wifiAvailable("B")
        assertEquals(listOf("register 0", "unregister 0"), actions.calls)
    }
}
