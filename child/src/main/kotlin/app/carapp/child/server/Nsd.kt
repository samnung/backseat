package app.carapp.child.server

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
import app.carapp.protocol.DEFAULT_PORT
import app.carapp.protocol.SERVICE_TYPE

/**
 * Advertises the server over Bonjour as `carapp` / `_carapp._tcp` while a Wi-Fi network is up, so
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

    private var wifiUp = false
    private var stopped = true
    private var listener: NsdManager.RegistrationListener? = null
    private var unregistering = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            wifiUp = true
            sync()
        }

        override fun onLost(network: Network) {
            wifiUp = false
            sync()
        }
    }

    fun start() {
        if (!stopped) return
        stopped = false
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        try {
            connectivity.registerNetworkCallback(request, networkCallback, main)
        } catch (e: RuntimeException) {
            // Without the callback, register at once and hope for the best.
            Log.e(TAG, "cannot watch the network", e)
            wifiUp = true
            sync()
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        try {
            connectivity.unregisterNetworkCallback(networkCallback)
        } catch (_: IllegalArgumentException) {
            // was never registered
        }
        wifiUp = false
        sync()
    }

    /** Brings the registration in line with [wifiUp] and [stopped], one step at a time. */
    private fun sync() {
        val wanted = wifiUp && !stopped
        val current = listener
        if (current != null) {
            if (wanted || unregistering) return // registered as wanted, or waiting for onServiceUnregistered
            unregistering = true
            try {
                nsd.unregisterService(current)
            } catch (e: IllegalArgumentException) {
                // Registration had not completed, so there is nothing to unregister.
                Log.w(TAG, "bonjour unregister: $e")
                listener = null
                unregistering = false
                sync()
            }
            return
        }
        if (!wanted) return
        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME
            serviceType = SERVICE_TYPE
            port = this@Nsd.port
        }
        val next = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                main.post { Log.i(TAG, "bonjour registered as '${info.serviceName}'") }
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                main.post {
                    Log.e(TAG, "bonjour registration failed, error $errorCode")
                    if (listener === this) {
                        listener = null
                        main.postDelayed({ sync() }, RETRY_MS)
                    }
                }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = released(this)

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.e(TAG, "bonjour unregistration failed, error $errorCode")
                released(this)
            }
        }
        listener = next
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, next)
        } catch (e: RuntimeException) {
            Log.e(TAG, "bonjour registration failed", e)
            listener = null
            main.postDelayed({ sync() }, RETRY_MS)
        }
    }

    private fun released(done: NsdManager.RegistrationListener) {
        main.post {
            if (listener === done) {
                listener = null
                unregistering = false
                sync() // the wish may have changed meanwhile
            }
        }
    }

    private companion object {
        const val TAG = "CarApp"
        const val SERVICE_NAME = "carapp"
        const val RETRY_MS = 5_000L
    }
}
