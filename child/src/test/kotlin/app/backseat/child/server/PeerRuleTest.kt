package app.backseat.child.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class PeerRuleTest {

    /** The phone's own addresses: the hotspot one and two global IPv6 ones in the same /64. */
    private val own = listOf(
        InetAddress.getByName("172.20.10.3"),
        InetAddress.getByName("2a00:1028:9192:1a2b:4c5d:6e7f:8091:a2b3"),
        InetAddress.getByName("2a00:1028:9192:1a2b::5"),
        InetAddress.getByName("fe80::1c2d:3e4f:5a6b:7c8d"),
    )

    private fun allows(peer: String) = PeerRule.allows(peer) { own }

    @Test fun ownNetworkPeersAreAllowed() {
        val allowed = listOf(
            "172.20.10.1", // the iPhone hotspot
            "::ffff:172.20.10.1", // the same, as the dual-stack socket may report it
            "192.168.1.20",
            "10.0.0.7",
            "172.16.0.1",
            "172.31.255.254",
            "169.254.10.20",
            "::ffff:169.254.10.20",
            "127.0.0.1", // adb forward, tests
            "localhost", // Ktor's in-process test engine; never looked up
            "::1",
            "::ffff:127.0.0.1",
            "fe80::1%wlan0",
            "fe80::1",
            "[fe80::abcd:1%25wlan0]",
            "fd12:3456:789a::1", // unique local
            "fc00::1",
            "2a00:1028:9192:1a2b::99", // global, in the phone's own /64
            "2A00:1028:9192:1A2B:FFFF:FFFF:FFFF:FFFF",
        )
        allowed.forEach { assertTrue(it, allows(it)) }
    }

    @Test fun everythingElseIsRefused() {
        val refused = listOf(
            "2a00:1028:9192:1a2c::99", // global, another /64
            "2001:db8::1",
            "8.8.8.8",
            "::ffff:8.8.8.8",
            "100.64.0.1", // carrier-grade NAT: the mobile network, not the phone's own
            "172.32.0.1",
            "172.15.255.255",
            "11.0.0.1",
            "fec0::1", // the old site-local range is not on the list
            "garbage",
            "",
            "localhost.example.com",
            "example.com",
            "unknown", // what Ktor reports for a socket without an address
            "1.2.3",
            "1.2.3.4.5",
            "256.1.1.1",
            "1.2.3.-4",
            "1::2::3",
            ":1:2:3:4:5:6:7",
            "1:2:3:4:5:6:7:8:9",
            "1:2:3:4:5:6:7",
            "12345::1",
            "g::1",
            "::ffff:300.1.1.1",
        )
        refused.forEach { assertFalse(it, allows(it)) }
    }

    @Test fun theOwnAddressesAreReadOnlyForAGlobalIpv6Peer() {
        var asked = 0
        val counting = { asked++; own }
        listOf("172.20.10.1", "8.8.8.8", "::1", "fe80::1", "fd00::1", "garbage").forEach { PeerRule.allows(it, counting) }
        assertEquals(0, asked)
        assertTrue(PeerRule.allows("2a00:1028:9192:1a2b::99", counting))
        assertEquals(1, asked)
    }

    @Test fun noOwnAddressesMeansNoGlobalPeer() {
        assertFalse(PeerRule.allows("2a00:1028:9192:1a2b::99") { emptyList() })
        assertTrue(PeerRule.allows("192.168.1.20") { emptyList() })
    }

    @Test fun anIpv4OwnAddressSharesNoSlash64() {
        // A mapped peer is IPv4 and follows the IPv4 rule only.
        assertFalse(PeerRule.allows("::ffff:8.8.8.9") { listOf(InetAddress.getByName("8.8.8.8")) })
    }

    @Test fun literalsParseToTheirAddress() {
        assertEquals(InetAddress.getByName("2001:db8::8:800:200c:417a"), PeerRule.parseLiteral("2001:DB8:0:0:8:800:200C:417A"))
        assertEquals(InetAddress.getByName("::"), PeerRule.parseLiteral("::"))
        assertEquals(InetAddress.getByName("1::"), PeerRule.parseLiteral("1::"))
        assertEquals(InetAddress.getByName("::2:3:4:5:6:7:8"), PeerRule.parseLiteral("::2:3:4:5:6:7:8"))
        assertEquals(InetAddress.getByName("64:ff9b::192.0.2.33"), PeerRule.parseLiteral("64:ff9b::192.0.2.33"))
        assertEquals(InetAddress.getByName("172.20.10.1"), PeerRule.parseLiteral("::ffff:172.20.10.1"))
        assertEquals(null, PeerRule.parseLiteral("1:2:3:4:5:6:7:8::"))
    }
}
