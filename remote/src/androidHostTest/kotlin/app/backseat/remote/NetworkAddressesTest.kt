package app.backseat.remote

import app.backseat.remote.net.InterfaceAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkAddressesTest {

    private fun nif(name: String, vararg addresses: String, up: Boolean = true, loopback: Boolean = false) =
        NetIf(name, up, loopback, addresses.map { InterfaceAddress(it, 24) })

    @Test fun wifiFirstThenTheOwnHotspot() {
        val interfaces = listOf(
            nif("lo", "127.0.0.1", loopback = true),
            nif("rmnet_data0", "10.143.2.9"),
            nif("wlan1", "192.168.49.1"),
            nif("wlan0", "192.168.1.37"),
        )
        assertEquals(
            listOf(InterfaceAddress("192.168.1.37", 24), InterfaceAddress("192.168.49.1", 24)),
            sweepAddresses(wifi = setOf("wlan0"), other = setOf("rmnet_data0"), interfaces = interfaces),
        )
    }

    @Test fun mobileDataIsNeverSweptEvenWhenTheSystemDoesNotListItsNetwork() {
        // An IMS or other restricted mobile network is invisible to apps, but its interface is up.
        val interfaces = listOf(nif("rmnet_data3", "10.20.30.40"), nif("ccmni1", "10.1.1.1"), nif("wlan0", "192.168.1.37"))
        assertEquals(listOf(InterfaceAddress("192.168.1.37", 24)), sweepAddresses(setOf("wlan0"), emptySet(), interfaces))
    }

    @Test fun anInterfaceOfAnotherNetworkIsNotTakenForAHotspotByItsName() {
        // A VPN or a mobile network on a wlan-named interface (unusual, but the system's word wins).
        val interfaces = listOf(nif("wlan2", "10.8.0.2"))
        assertEquals(emptyList(), sweepAddresses(emptySet(), setOf("wlan2"), interfaces))
    }

    @Test fun downAndLoopbackInterfacesAreLeftOut() {
        val interfaces = listOf(nif("wlan0", "192.168.1.37", up = false), nif("ap0", "192.168.43.1"))
        assertEquals(listOf(InterfaceAddress("192.168.43.1", 24)), sweepAddresses(setOf("wlan0"), emptySet(), interfaces))
    }

    @Test fun hotspotNames() {
        listOf("wlan0", "wlan1", "swlan0", "ap0", "ap1", "softap0", "rndis0", "ncm0", "bt-pan").forEach {
            assertTrue(looksLikeHotspot(it), it)
        }
        listOf("rmnet0", "rmnet_data0", "ccmni0", "tun0", "lo", "dummy0", "eth0", "p2p0", "wlan", "xwlan0", "bt-pan1").forEach {
            assertFalse(looksLikeHotspot(it), it)
        }
    }
}
