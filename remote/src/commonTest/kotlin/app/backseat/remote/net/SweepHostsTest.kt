package app.backseat.remote.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SweepHostsTest {

    private val hotspot = (2..14).map { "172.20.10.$it" }

    @Test fun withoutAnyAddressItIsTheHotspotRange() {
        assertEquals(hotspot, sweepHosts(emptyList()))
        assertEquals(hotspot, HOTSPOT_HOSTS)
    }

    @Test fun onAHomeWifiEveryOtherHostOfItsSlash24IsAdded() {
        val hosts = sweepHosts(listOf(InterfaceAddress("192.168.1.37", 24)))
        assertEquals(hotspot, hosts.take(13))
        val lan = hosts.drop(13)
        assertEquals(253, lan.size) // .1 .. .254 without the phone's own .37
        assertEquals("192.168.1.1", lan.first())
        assertEquals("192.168.1.254", lan.last())
        assertFalse("192.168.1.37" in lan)
        assertFalse("192.168.1.0" in lan)
        assertFalse("192.168.1.255" in lan)
    }

    @Test fun aWiderNetworkIsSweptOnlyInTheSlash24OfTheAddress() {
        val lan = sweepHosts(listOf(InterfaceAddress("10.20.30.40", 16))).drop(13)
        assertEquals(253, lan.size)
        assertTrue(lan.all { it.startsWith("10.20.30.") })
        val big = sweepHosts(listOf(InterfaceAddress("10.20.30.40", 8))).drop(13)
        assertEquals(lan, big)
    }

    @Test fun aNarrowerNetworkIsSweptOnlyWithinItself() {
        // Joined to an iPhone's hotspot: 172.20.10.0/28. Only the router (.1) is new; the rest is the
        // hotspot range, without the phone's own address.
        val joined = sweepHosts(listOf(InterfaceAddress("172.20.10.3", 28)))
        assertEquals(hotspot - "172.20.10.3" + "172.20.10.1", joined)
        // A /30 has two usable hosts: the other one is swept.
        assertEquals(hotspot + "192.168.7.6", sweepHosts(listOf(InterfaceAddress("192.168.7.5", 30))))
        // A /31 (two hosts, both usable) and a /32 (none other).
        assertEquals(hotspot + "192.168.7.4", sweepHosts(listOf(InterfaceAddress("192.168.7.5", 31))))
        assertEquals(hotspot, sweepHosts(listOf(InterfaceAddress("192.168.7.5", 32))))
    }

    @Test fun thePhonesOwnHotspotIsSweptToo() {
        // Wi-Fi at home and the phone's own tethering interface, which the player joined.
        val hosts = sweepHosts(
            listOf(InterfaceAddress("192.168.1.37", 24), InterfaceAddress("192.168.49.1", 24)),
        )
        assertEquals(13 + 253 + 253, hosts.size)
        assertTrue("192.168.49.2" in hosts)
        assertTrue("192.168.49.254" in hosts)
        assertFalse("192.168.49.1" in hosts)
        assertEquals(hosts.size, hosts.toSet().size)
    }

    @Test fun atMostTwoNetworksAreSwept() {
        val hosts = sweepHosts(
            listOf(
                InterfaceAddress("192.168.1.37", 24),
                InterfaceAddress("192.168.49.1", 24),
                InterfaceAddress("10.0.0.5", 24),
            ),
        )
        assertEquals(13 + 253 + 253, hosts.size)
        assertFalse(hosts.any { it.startsWith("10.0.0.") })
        assertTrue(hosts.size <= 13 + 2 * 254)
    }

    @Test fun twoAddressesInTheSameSlash24CountOnce() {
        val hosts = sweepHosts(
            listOf(
                InterfaceAddress("192.168.1.37", 24),
                InterfaceAddress("192.168.1.38", 24),
                InterfaceAddress("192.168.49.1", 24),
            ),
        )
        assertEquals(hosts.size, hosts.toSet().size)
        assertTrue("192.168.49.2" in hosts) // the third address is the second network, not dropped
        assertFalse("192.168.1.37" in hosts) // both own addresses are left out
        assertFalse("192.168.1.38" in hosts)
    }

    @Test fun onlyPrivateAddressesAreSwept() {
        val notPrivate = listOf(
            InterfaceAddress("100.64.3.7", 24), // carrier-grade NAT
            InterfaceAddress("8.8.4.4", 24), // public
            InterfaceAddress("127.0.0.1", 8), // loopback
            InterfaceAddress("169.254.10.20", 16), // link-local
            InterfaceAddress("172.32.0.5", 24), // just outside 172.16/12
            InterfaceAddress("fe80::1", 64), // not IPv4
            InterfaceAddress("192.168.1", 24), // not an address
        )
        assertEquals(hotspot, sweepHosts(notPrivate))
        // They do not use up the two networks either.
        val hosts = sweepHosts(notPrivate + InterfaceAddress("172.31.9.9", 24))
        assertEquals(13 + 253, hosts.size)
    }

    @Test fun aNonsensicalPrefixIsIgnored() {
        assertEquals(hotspot, sweepHosts(listOf(InterfaceAddress("192.168.1.37", 33))))
        assertEquals(hotspot, sweepHosts(listOf(InterfaceAddress("192.168.1.37", -1))))
    }
}
