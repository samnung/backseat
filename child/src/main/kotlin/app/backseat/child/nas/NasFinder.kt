package app.backseat.child.nas

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import app.backseat.protocol.NasPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.time.Duration.Companion.seconds

/** Looks for file sharing announced on the network, as most NASes do. One that is not found can still be typed in. */
class NasFinder(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val oneAtATime = Mutex() // Android resolves only one service at a time

    suspend fun find(): List<NasPlace> = oneAtATime.withLock {
        val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { seen.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) { seen.close() }
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
        }
        val places = linkedSetOf<NasPlace>()
        try {
            nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            withTimeoutOrNull(LOOKING) {
                for (info in seen) resolve(info)?.let { places += NasPlace(info.serviceName, it) }
            }
        } catch (e: CancellationException) {
            throw e // it is a RuntimeException too
        } catch (e: RuntimeException) {
            Log.w(TAG, "nas: cannot look around: ${e.javaClass.simpleName}")
        } finally {
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: IllegalArgumentException) {
                // it never started
            }
        }
        places.sortedBy { it.name.lowercase() }
    }

    @Suppress("DEPRECATION") // what replaces it is new in Android 14
    private suspend fun resolve(info: NsdServiceInfo): String? {
        val answer = CompletableDeferred<String?>()
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) {
                val address = (resolved.host as? Inet4Address)?.hostAddress
                answer.complete(address?.let { if (resolved.port == SMB_PORT || resolved.port == 0) it else "$it:${resolved.port}" })
            }
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) { answer.complete(null) }
        })
        return withTimeoutOrNull(RESOLVING) { answer.await() }
    }

    private companion object {
        const val TAG = "Backseat"
        const val TYPE = "_smb._tcp"
        const val SMB_PORT = 445
        val LOOKING = 5.seconds
        val RESOLVING = 2.seconds
    }
}
