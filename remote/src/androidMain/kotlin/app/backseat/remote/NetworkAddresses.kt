package app.backseat.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import app.backseat.remote.net.InterfaceAddress
import app.backseat.remote.net.sweepHosts
import java.net.Inet4Address
import java.net.NetworkInterface

/** One network interface as the system lists it ([NetworkInterface]), with its IPv4 addresses. */
internal data class NetIf(val name: String, val up: Boolean, val loopback: Boolean, val addresses: List<InterfaceAddress>)

/**
 * The addresses whose networks a sweep covers, in order ([sweepHosts] takes the first two networks):
 *
 * 1. the interfaces of the Wi-Fi (or Ethernet) networks the system reports ([wifi]): joined to a
 *    hotspot or a home Wi-Fi;
 * 2. then interfaces that no network of the system's uses, named like a hotspot or tethering
 *    interface: the phone's own hotspot, which the player may have joined. Android does not report
 *    those as networks, so they are recognised by name.
 *
 * Interfaces of any other network ([other]: mobile data, VPN) are never swept, and neither are
 * interfaces that are down, loopback, or named otherwise (mobile data's `rmnet` even when the system
 * does not list it).
 */
internal fun sweepAddresses(wifi: Set<String>, other: Set<String>, interfaces: List<NetIf>): List<InterfaceAddress> {
    val usable = interfaces.filter { it.up && !it.loopback }
    val first = usable.filter { it.name in wifi }
    val then = usable.filter { it.name !in wifi && it.name !in other && looksLikeHotspot(it.name) }
    return (first + then).flatMap { it.addresses }
}

/** `wlan1`, `swlan0`, `ap0`, `softap0` (Wi-Fi hotspot), `rndis0`, `ncm0` (USB), `bt-pan` (Bluetooth). */
internal fun looksLikeHotspot(name: String): Boolean = HOTSPOT_NAMES.matches(name)

private val HOTSPOT_NAMES = Regex("(wlan|swlan|ap|softap|rndis|ncm)\\d+|bt-pan")

/**
 * The hosts to sweep now: reads this phone's interfaces and networks. Needs `ACCESS_NETWORK_STATE`
 * only; never throws (on any failure, the iPhone hotspot range alone).
 */
internal class NetworkAddresses(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    fun sweep(): List<String> {
        val addresses = try {
            read()
        } catch (e: Exception) {
            Log.w(TAG, "cannot read the networks: $e")
            emptyList()
        }
        return sweepHosts(addresses).also { Log.i(TAG, "sweep ${it.size} hosts, networks $addresses") }
    }

    private fun read(): List<InterfaceAddress> {
        val wifi = mutableSetOf<String>()
        val other = mutableSetOf<String>()
        @Suppress("DEPRECATION") // the callback API needs a long-lived registration; one look per search is enough
        for (network in connectivity?.allNetworks.orEmpty()) {
            val name = connectivity?.getLinkProperties(network)?.interfaceName ?: continue
            val caps = connectivity.getNetworkCapabilities(network) ?: continue
            val local = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (local && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) wifi += name else other += name
        }
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().map { nif ->
            NetIf(
                name = nif.name,
                up = nif.isUp,
                loopback = nif.isLoopback,
                addresses = nif.interfaceAddresses.mapNotNull { a ->
                    (a.address as? Inet4Address)?.hostAddress?.let { InterfaceAddress(it, a.networkPrefixLength.toInt()) }
                },
            )
        }
        return sweepAddresses(wifi, other, interfaces)
    }

    private companion object {
        const val TAG = "Backseat"
    }
}
