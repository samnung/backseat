package app.backseat.remote.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BonjourHostsTest {

    @Test fun privateAndLinkLocalIpv4AreLocal() {
        for (host in listOf("10.0.0.1", "10.255.255.255", "172.16.0.1", "172.20.10.2", "172.31.255.255", "192.168.1.20", "169.254.3.4")) {
            assertTrue(isLocalIpv4(host), host)
        }
    }

    @Test fun everythingElseIsNotLocalIpv4() {
        for (host in listOf(
            "8.8.8.8", "100.64.0.1", "172.15.0.1", "172.32.0.1", "192.169.0.1", "169.255.0.1", "127.0.0.1", "0.0.0.0",
            "11.0.0.1", "1.2.3", "1.2.3.4.5", "256.0.0.1", "10.0.0.-1", "10.0.0.1a", "", "garbage", "backseat.local",
            "fe80::1", "::ffff:192.168.1.1",
        )) {
            assertFalse(isLocalIpv4(host), host)
        }
    }

    @Test fun admitsLocalAddressesAndLocalNamesOnce() {
        val hosts = BonjourHosts()
        assertTrue(hosts.admit("192.168.1.20"))
        assertFalse(hosts.admit("192.168.1.20")) // the same service on another interface
        assertTrue(hosts.admit("Galaxy-Note20.local"))
        assertFalse(hosts.admit("8.8.8.8"))
        assertFalse(hosts.admit("203.0.113.5"))
        assertFalse(hosts.admit("127.0.0.1"))
        assertFalse(hosts.admit("example.com"))
        assertFalse(hosts.admit(".local"))
        assertFalse(hosts.admit("fe80::1%en0"))
    }

    @Test fun atMostEightHostsPerSearch() {
        val hosts = BonjourHosts()
        val admitted = (1..20).map { "192.168.1.$it" }.filter(hosts::admit)
        assertEquals((1..8).map { "192.168.1.$it" }, admitted)
        assertFalse(hosts.admit("printer.local"))
        // A new search starts afresh.
        assertTrue(BonjourHosts().admit("192.168.1.20"))
    }
}
