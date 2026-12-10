package app.backseat.child.server

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.backseat.protocol.DEFAULT_PORT
import app.backseat.protocol.SERVICE_TYPE

/**
 * Advertises the server over Bonjour as `backseat` / `_backseat._tcp` while a Wi-Fi network is up, so
 * remotes can find it without an address. [start] and [stop] must be called on the main thread.
 *
 * All state is touched on the main thread only: the network callback is registered with the main
 * handler, and NSD callbacks (which arrive on an NSD thread) are posted to it. The listener is kept
 * until `onServiceUnregistered`, and a new registration is made only after that.
 */
class Nsd(context: Context, private val port: Int = DEFAULT_PORT) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableMapOf<Int, NsdManager.RegistrationListener>()
    private var watching = false

    private val state: DiscoveryState = DiscoveryState(object : DiscoveryState.Actions {
        override fun register(id: Int) {
            val info = NsdServiceInfo().apply {
                serviceName = SERVICE_NAME
                serviceType = SERVICE_TYPE
                port = this@Nsd.port
            }
            val listener = listener(id)
            listeners[id] = listener
            try {
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (e: RuntimeException) {
                listeners.remove(id)
                Log.e(TAG, "bonjour registration failed", e)
                throw e
            }
        }

        override fun unregister(id: Int) {
            val listener = listeners[id] ?: return
            try {
                nsd.unregisterService(listener)
            } catch (e: IllegalArgumentException) {
                // Registration had not completed, so there is nothing to unregister.
                Log.w(TAG, "bonjour unregister: $e")
                listeners.remove(id)
                throw e
            }
        }

        override fun retryLater() {
            main.postDelayed({ state.sync() }, RETRY_MS)
        }
    })

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = state.wifiAvailable(network)
        override fun onLost(network: Network) = state.wifiLost(network)
    }

    fun start() {
        if (watching) return
        watching = true
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        try {
            connectivity.registerNetworkCallback(request, networkCallback, main)
        } catch (e: RuntimeException) {
            // Without the callback, register at once and hope for the best.
            Log.e(TAG, "cannot watch the network", e)
            state.wifiAvailable(Unit)
        }
        state.start()
    }

    fun stop() {
        if (!watching) return
        watching = false
        try {
            connectivity.unregisterNetworkCallback(networkCallback)
        } catch (_: IllegalArgumentException) {
            // was never registered
        }
        state.stop()
    }

    private fun listener(id: Int) = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) {
            main.post { Log.i(TAG, "bonjour registered as '${info.serviceName}'") }
        }

        override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
            main.post {
                Log.e(TAG, "bonjour registration failed, error $errorCode")
                listeners.remove(id)
                state.failed(id)
            }
        }

        override fun onServiceUnregistered(info: NsdServiceInfo) = gone()

        override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
            Log.e(TAG, "bonjour unregistration failed, error $errorCode")
            gone()
        }

        private fun gone() {
            main.post {
                listeners.remove(id)
                state.released(id)
            }
        }
    }

    private companion object {
        const val TAG = "Backseat"
        const val SERVICE_NAME = "backseat"
        const val RETRY_MS = 5_000L
    }
}
