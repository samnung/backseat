package app.backseat.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import app.backseat.protocol.SERVICE_TYPE
import app.backseat.remote.net.BonjourHosts
import app.backseat.remote.net.ServiceBrowser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.Executor

/**
 * Bonjour on Android's `NsdManager`, the counterpart of the iPhone's `BonjourBrowser`: each collection
 * is one search for `_backseat._tcp`, ended (and everything it registered released) when the
 * collection ends. Each service found is resolved, and every IPv4 address it has goes through
 * [BonjourHosts] (local addresses only, at most eight per search). The player advertises no TXT
 * record (`child/.../server/Nsd.kt`); its addresses come from the resolve.
 *
 * Android 14+ (API 34) resolves with `registerServiceInfoCallback`, which reports all of a service's
 * addresses, as they change. Before that, `resolveService` reports one address (`host`), and only one
 * resolve may run at a time, so they are queued. Unlike iOS, Android gives no host name to fall back
 * on when a service has only IPv6 addresses (which [BonjourHosts] does not take): such a player is
 * found by the sweep instead.
 *
 * Every callback is handed to the main thread; all state is touched there only. One log line per search.
 */
class NsdBrowser(context: Context, private val type: String = SERVICE_TYPE) : ServiceBrowser {
    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)

    override fun browse(): Flow<String> = callbackFlow {
        val manager = nsd ?: run {
            close()
            return@callbackFlow
        }
        val search = NsdSearch(manager, this)
        search.start(type)
        awaitClose { search.stop() }
    }.flowOn(Dispatchers.Main)
}

private class NsdSearch(private val nsd: NsdManager, private val out: ProducerScope<String>) {
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { main.post(it) }
    private val started = SystemClock.elapsedRealtime()
    private val hosts = BonjourHosts()
    private val log = mutableListOf<String>()
    private var failure: String? = null
    private var stopped = false
    private var discovering = false

    /** Android 14+: one callback per service being followed. */
    private val following = mutableListOf<Any>()

    /** Before Android 14: services waiting for the one resolve that may run. */
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = onMain {
            discovering = false
            failure = "browse failed: error $errorCode"
            out.close()
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

        override fun onServiceFound(info: NsdServiceInfo) = onMain { found(info) }

        override fun onServiceLost(info: NsdServiceInfo) = Unit
    }

    fun start(type: String) {
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery)
            discovering = true
        } catch (e: RuntimeException) {
            failure = "browse failed: $e"
            out.close()
        }
    }

    /** Called on the collector's thread, the main thread. */
    fun stop() {
        if (stopped) return
        stopped = true
        if (discovering) {
            try {
                nsd.stopServiceDiscovery(discovery)
            } catch (e: IllegalArgumentException) {
                // never started
            }
        }
        if (Build.VERSION.SDK_INT >= 34) stopFollowing()
        queue.clear()
        val ms = SystemClock.elapsedRealtime() - started
        val text = failure ?: if (log.isEmpty()) "found nothing in $ms ms" else log.joinToString(", ")
        Log.i(TAG, "bonjour $text")
    }

    private fun found(info: NsdServiceInfo) {
        if (stopped) return
        if (Build.VERSION.SDK_INT >= 34) {
            follow(info)
        } else {
            queue += info
            resolveNext()
        }
    }

    @RequiresApi(34)
    private fun follow(info: NsdServiceInfo) {
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
            override fun onServiceUpdated(updated: NsdServiceInfo) = onMain { addresses(updated, updated.hostAddresses) }
            override fun onServiceLost() = Unit
            override fun onServiceInfoCallbackUnregistered() = Unit
        }
        try {
            nsd.registerServiceInfoCallback(info, mainExecutor, callback)
            following += callback
        } catch (e: RuntimeException) {
            Log.w(TAG, "bonjour: cannot resolve ${info.serviceName}: $e")
        }
    }

    @RequiresApi(34)
    private fun stopFollowing() {
        for (callback in following) {
            try {
                nsd.unregisterServiceInfoCallback(callback as NsdManager.ServiceInfoCallback)
            } catch (e: IllegalArgumentException) {
                // registration had failed
            }
        }
        following.clear()
    }

    @Suppress("DEPRECATION") // resolveService is the only resolve before API 34
    private fun resolveNext() {
        if (stopped || resolving) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = onMain {
                resolving = false
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && !stopped) {
                    // Another resolve of this app's is still running: try again shortly.
                    queue.addFirst(info)
                    main.postDelayed({ resolveNext() }, RETRY_MS)
                } else {
                    resolveNext()
                }
            }

            override fun onServiceResolved(resolved: NsdServiceInfo) = onMain {
                resolving = false
                addresses(resolved, listOfNotNull(resolved.host))
                resolveNext()
            }
        }
        try {
            nsd.resolveService(info, listener)
        } catch (e: RuntimeException) {
            resolving = false
            Log.w(TAG, "bonjour: cannot resolve ${info.serviceName}: $e")
        }
    }

    private fun addresses(info: NsdServiceInfo, addresses: List<InetAddress>) {
        if (stopped) return
        for (address in addresses) {
            val host = (address as? Inet4Address)?.hostAddress ?: continue
            if (!hosts.admit(host)) continue // not local, already emitted, or over the limit
            log += "${info.serviceName} -> $host at ${SystemClock.elapsedRealtime() - started} ms"
            out.trySend(host)
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private companion object {
        const val TAG = "Backseat"
        const val RETRY_MS = 100L
    }
}
