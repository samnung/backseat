package app.backseat.child.server

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Which peers the server answers: only those on the phone's own network (spec 8.2: the Wi-Fi's
 * password is the boundary). Allowed are loopback; private IPv4 (10/8, 172.16/12, 192.168/16) and
 * link-local IPv4 (169.254/16), also as IPv4-mapped IPv6; link-local (fe80::/10) and unique-local
 * (fc00::/7) IPv6; and any IPv6 peer in the same /64 as one of the phone's own current addresses,
 * which keeps a second iPhone's IPv6 path on the hotspot. Everything else, and anything that is not
 * an IP literal (`localhost` aside), is refused: a global address (the mobile network, or the internet over IPv6) never
 * gets an answer.
 *
 * `java.net` only, and no name is ever looked up: literals are parsed here, byte by byte.
 */
object PeerRule {

    /**
     * True when [peer], an IP literal as the server reports the socket's peer (an IPv6 zone and
     * brackets allowed), may be answered. [own] gives the phone's own addresses; it is asked only for
     * a global IPv6 peer.
     */
    fun allows(peer: String, own: () -> List<InetAddress> = ::ownAddresses): Boolean {
        // Ktor's in-process test engine reports this name; a real socket's peer is always a literal.
        // It is loopback by definition (RFC 6761), so it is never looked up.
        if (peer.equals(LOCALHOST, ignoreCase = true)) return true
        val address = parseLiteral(peer) ?: return false
        return when (address) {
            is Inet4Address -> address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress
            is Inet6Address -> address.isLoopbackAddress || address.isLinkLocalAddress || isUniqueLocal(address) ||
                own().any { it is Inet6Address && sameSlash64(it, address) }
            else -> false
        }
    }

    /**
     * The address [text] spells, or null when it is not an IPv4 or IPv6 literal. An IPv4-mapped IPv6
     * address comes back as the IPv4 one. Never looks anything up.
     */
    fun parseLiteral(text: String): InetAddress? {
        val bare = text.trim().removePrefix("[").removeSuffix("]").substringBefore('%')
        val bytes = ipv4Bytes(bare) ?: ipv6Bytes(bare) ?: return null
        return InetAddress.getByAddress(bytes) // from bytes: no lookup; a mapped address becomes Inet4Address
    }

    /** The phone's current addresses, on every interface that is up; none if they cannot be read. */
    fun ownAddresses(): List<InetAddress> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp }.getOrDefault(false) }
            .flatMap { it.inetAddresses.toList() }
    } catch (e: Exception) {
        emptyList()
    }

    private const val LOCALHOST = "localhost"

    private fun isUniqueLocal(address: Inet6Address): Boolean = (address.address[0].toInt() and 0xFE) == 0xFC

    private fun sameSlash64(a: Inet6Address, b: Inet6Address): Boolean {
        val x = a.address
        val y = b.address
        return (0 until 8).all { x[it] == y[it] }
    }

    /** `a.b.c.d`, each part 0..255 in decimal. */
    private fun ipv4Bytes(text: String): ByteArray? {
        val parts = text.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        parts.forEachIndexed { i, part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            val value = part.toInt()
            if (value > 255) return null
            bytes[i] = value.toByte()
        }
        return bytes
    }

    /** RFC 4291 text: eight groups of 1-4 hex digits, `::` once for one or more zero groups, an IPv4 tail allowed. */
    private fun ipv6Bytes(text: String): ByteArray? {
        if (':' !in text) return null
        val halves = text.split("::")
        if (halves.size > 2) return null
        val compressed = halves.size == 2
        val head = groups(halves[0], ipv4TailAllowed = !compressed) ?: return null
        val tail = if (compressed) groups(halves[1], ipv4TailAllowed = true) ?: return null else emptyList()
        val words = head.size + tail.size
        if (compressed && words > 7 || !compressed && words != 8) return null
        val all = head + List(8 - words) { 0 } + tail
        return ByteArray(16) { i -> (all[i / 2] shr (if (i % 2 == 0) 8 else 0)).toByte() }
    }

    /** The 16-bit words of [part] (`a:b:c`, the last one possibly `d.d.d.d` for two); empty for an empty part. */
    private fun groups(part: String, ipv4TailAllowed: Boolean): List<Int>? {
        if (part.isEmpty()) return emptyList()
        val texts = part.split(':')
        val words = mutableListOf<Int>()
        texts.forEachIndexed { i, group ->
            if (ipv4TailAllowed && i == texts.lastIndex && '.' in group) {
                val v4 = ipv4Bytes(group) ?: return null
                words += ((v4[0].toInt() and 0xFF) shl 8) or (v4[1].toInt() and 0xFF)
                words += ((v4[2].toInt() and 0xFF) shl 8) or (v4[3].toInt() and 0xFF)
            } else {
                if (group.isEmpty() || group.length > 4) return null
                if (!group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                words += group.toInt(16)
            }
        }
        return words
    }
}
