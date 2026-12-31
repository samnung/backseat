package app.backseat.child.nas

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The Wi-Fi network the phone is on, unless Android calls it metered (a phone's hotspot mostly is); null without one. */
class FreeWifi(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val _network = MutableStateFlow<Network?>(null)
    val network: StateFlow<Network?> = _network.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { _network.value = network }
        // Lost, or metered from now on.
        override fun onLost(network: Network) { _network.compareAndSet(network, null) }
    }

    fun start() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) // the NAS is all that is needed
            .build()
        try {
            connectivity.registerNetworkCallback(request, callback)
        } catch (e: RuntimeException) {
            Log.e("Backseat", "cannot watch the Wi-Fi", e)
        }
    }

    fun stop() = try {
        connectivity.unregisterNetworkCallback(callback)
    } catch (_: IllegalArgumentException) {
        // was never registered
    }
}
