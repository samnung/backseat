package app.backseat.remote.net

/**
 * True for an IPv4 literal on a local network: private (10/8, 172.16/12, 192.168/16) or link-local
 * (169.254/16). The same ranges the player answers on IPv4.
 */
fun isLocalIpv4(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    val bytes = parts.map { part ->
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return false
        part.toInt().takeIf { it <= 255 } ?: return false
    }
    val (a, b) = bytes
    return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
}

/**
 * What one Bonjour search may hand to discovery: local IPv4 addresses ([isLocalIpv4]) and `.local`
 * host names, each once, and at most [max] in all. Anyone on the Wi-Fi can announce `_backseat._tcp`
 * with any address; nothing outside the local network is ever pinged because of it.
 */
class BonjourHosts(private val max: Int = MAX_HOSTS_PER_SEARCH) {
    private val admitted = mutableSetOf<String>()

    /** True when [host] may be emitted now; it then counts towards [max]. */
    fun admit(host: String): Boolean {
        if (admitted.size >= max) return false
        if (!isLocalIpv4(host) && !isLocalName(host)) return false
        return admitted.add(host)
    }

    private fun isLocalName(host: String): Boolean =
        host.endsWith(LOCAL_SUFFIX, ignoreCase = true) && host.length > LOCAL_SUFFIX.length &&
            host.all { it.isLetterOrDigit() || it == '-' || it == '.' }

    private companion object {
        const val MAX_HOSTS_PER_SEARCH = 8
        const val LOCAL_SUFFIX = ".local"
    }
}
