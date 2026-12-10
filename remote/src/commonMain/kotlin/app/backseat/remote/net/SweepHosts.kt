package app.backseat.remote.net

/** One IPv4 address of this phone's network interfaces, with its prefix length (`192.168.1.37`, 24). */
data class InterfaceAddress(val address: String, val prefixLength: Int)

/** The iPhone's personal hotspot hands out `172.20.10.2` to `.14`; the remote sweeps them wherever it runs. */
val HOTSPOT_HOSTS: List<String> = (2..14).map { "172.20.10.$it" }

/** At most this many of the phone's networks are swept: its Wi-Fi and its own hotspot. */
private const val MAX_SWEPT_NETWORKS = 2

/**
 * The hosts one sweep pings: [HOTSPOT_HOSTS], then every other host of the networks of [addresses]
 * (in their order), so the player is found on whatever network this phone shares with it: joined to
 * an iPhone's hotspot, running a hotspot the player joined, or on a shared Wi-Fi.
 *
 * - Only private IPv4 addresses (10/8, 172.16/12, 192.168/16) count; link-local, loopback, carrier
 *   NAT, public and IPv6 addresses are ignored.
 * - A network is the address's own subnet when that is a /24 or narrower, otherwise the /24 that holds
 *   the address, so one network is at most 254 hosts. Two addresses in the same /24 are one network.
 * - At most [MAX_SWEPT_NETWORKS] networks; the rest are ignored. The list is at most 13 + 2 × 254.
 * - The phone's own addresses are never in it, and no host is in it twice.
 */
fun sweepHosts(addresses: List<InterfaceAddress>): List<String> {
    val networks = mutableListOf<IntRange>()
    val own = mutableSetOf<Int>()
    for ((address, prefix) in addresses) {
        if (prefix !in 0..32) continue
        val ip = parseIpv4(address) ?: continue
        if (!isPrivate(ip)) continue
        own += ip
        if (networks.size >= MAX_SWEPT_NETWORKS) continue
        val range = hostsOf(ip, maxOf(prefix, 24))
        if (networks.none { ip in it }) networks += range
    }
    val out = LinkedHashSet<String>()
    HOTSPOT_HOSTS.filter { parseIpv4(it) !in own }.forEach { out += it }
    for (range in networks) {
        for (ip in range) if (ip !in own) out += formatIpv4(ip)
    }
    return out.toList()
}

/** The usable hosts of the subnet of [ip] with [prefix] (24..32): without network and broadcast, except in a /31 or /32. */
private fun hostsOf(ip: Int, prefix: Int): IntRange {
    val size = 1L shl (32 - prefix)
    val mask = (-1L shl (32 - prefix)).toInt()
    val network = ip and mask
    return when {
        size <= 2 -> network..(network + size.toInt() - 1)
        else -> (network + 1)..(network + size.toInt() - 2)
    }
}

private fun isPrivate(ip: Int): Boolean {
    val a = (ip ushr 24) and 0xFF
    val b = (ip ushr 16) and 0xFF
    return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
}

private fun parseIpv4(text: String): Int? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    var ip = 0
    for (part in parts) {
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
        val byte = part.toInt()
        if (byte > 255) return null
        ip = (ip shl 8) or byte
    }
    return ip
}

private fun formatIpv4(ip: Int): String =
    "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}"
