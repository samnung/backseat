package app.backseat.remote

import app.backseat.remote.net.BonjourHosts
import app.backseat.remote.net.ServiceBrowser
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import platform.Foundation.NSData
import platform.Foundation.NSDefaultRunLoopMode
import platform.Foundation.NSLog
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.darwin.NSObject
import platform.posix.AF_INET
import kotlin.time.TimeSource

/**
 * Bonjour with `NSNetServiceBrowser` and `NSNetService` resolve: unlike Network.framework's
 * browser, a resolve hands back plain addresses and a host name, which `NSURLSession` (the Darwin
 * engine) can use for HTTP and the WebSocket alike.
 *
 * Each collection is one search, on the main run loop; it ends, and everything it made is released,
 * when the collection ends. Each service found is resolved, and every private or link-local IPv4
 * address it has is emitted; a service with no IPv4 address at all emits its `.local` host name
 * instead. Nothing else (public or loopback addresses, other names, IPv6 literals) is emitted, and at
 * most eight hosts per search ([BonjourHosts]). One log line per search.
 */
class BonjourBrowser(
    private val type: String = "_backseat._tcp",
    private val domain: String = "local.",
) : ServiceBrowser {
    override fun browse(): Flow<String> = callbackFlow {
        val search = Search(this)
        search.start(type, domain)
        awaitClose { search.stop() }
    }.flowOn(Dispatchers.Main)
}

/** Lives on the main thread, from [start] to [stop]. Holds every delegate and service it uses. */
@OptIn(ExperimentalForeignApi::class)
private class Search(private val out: ProducerScope<String>) {
    private val started = TimeSource.Monotonic.markNow()
    private var browser: NSNetServiceBrowser? = null
    private val services = mutableListOf<NSNetService>()
    private val hosts = BonjourHosts()
    private val log = mutableListOf<String>()
    private var failure: String? = null

    // Kotlin/Native delegates are weak on the Objective-C side; these fields keep them alive.
    private val browserDelegate = object : NSObject(), NSNetServiceBrowserDelegateProtocol {
        override fun netServiceBrowser(browser: NSNetServiceBrowser, didFindService: NSNetService, moreComing: Boolean) =
            resolve(didFindService)

        override fun netServiceBrowser(browser: NSNetServiceBrowser, didNotSearch: Map<Any?, *>) {
            failure = "browse failed: $didNotSearch"
            out.close()
        }
    }

    private val serviceDelegate = object : NSObject(), NSNetServiceDelegateProtocol {
        override fun netServiceDidResolveAddress(sender: NSNetService) = resolved(sender)
    }

    fun start(type: String, domain: String) {
        val b = NSNetServiceBrowser()
        browser = b
        b.delegate = browserDelegate
        onMainRunLoop(b::removeFromRunLoop, b::scheduleInRunLoop)
        b.searchForServicesOfType(type, inDomain = domain)
    }

    fun stop() {
        browser?.let {
            it.delegate = null
            it.stop()
        }
        browser = null
        for (service in services) {
            service.delegate = null
            service.stop()
        }
        services.clear()
        val ms = started.elapsedNow().inWholeMilliseconds
        val text = failure ?: if (log.isEmpty()) "found nothing in $ms ms" else log.joinToString(", ")
        NSLog("Backseat: bonjour $text".replace("%", "%%")) // the text is the format; NSLog's varargs take no Kotlin String
    }

    private fun resolve(service: NSNetService) {
        // The same service may be reported once per network interface; each is resolved.
        services += service
        service.delegate = serviceDelegate
        onMainRunLoop(service::removeFromRunLoop, service::scheduleInRunLoop)
        service.resolveWithTimeout(RESOLVE_TIMEOUT_S)
    }

    private fun resolved(service: NSNetService) {
        val addresses = service.addresses.orEmpty().filterIsInstance<NSData>().mapNotNull(::ipv4)
        for (address in addresses) emit(service, address)
        if (addresses.isNotEmpty()) return
        // Only IPv6 so far. The A record often follows the AAAA one within milliseconds; give it a
        // moment before falling back to the host name, which NSURLSession resolves itself.
        out.launch {
            delay(HOST_NAME_GRACE_MS)
            val now = service.addresses.orEmpty().filterIsInstance<NSData>()
            if (now.none { ipv4(it) != null }) {
                service.hostName?.removeSuffix(".")?.takeIf { it.isNotBlank() }?.let { emit(service, it) }
            }
        }
    }

    private fun emit(service: NSNetService, host: String) {
        if (!hosts.admit(host)) return // not local, already emitted, or over the limit
        log += "${service.name} -> $host at ${started.elapsedNow().inWholeMilliseconds} ms"
        out.trySend(host)
    }

    private fun onMainRunLoop(remove: (NSRunLoop, String) -> Unit, schedule: (NSRunLoop, String) -> Unit) {
        // Created on the main thread, so scheduled there in the default mode; common modes keep the
        // callbacks coming while a list is being scrolled.
        val default = NSDefaultRunLoopMode ?: return
        val common = NSRunLoopCommonModes ?: return
        remove(NSRunLoop.currentRunLoop, default)
        schedule(NSRunLoop.mainRunLoop, common)
    }

    private companion object {
        const val RESOLVE_TIMEOUT_S = 5.0
        const val HOST_NAME_GRACE_MS = 300L
    }
}

/** `a.b.c.d` for a `sockaddr_in`, otherwise `null`. */
@OptIn(ExperimentalForeignApi::class)
private fun ipv4(data: NSData): String? {
    if (data.length < 8u) return null
    val bytes = data.bytes?.reinterpret<UByteVar>() ?: return null
    if (bytes[1].toInt() != AF_INET) return null // sa_len, sa_family, port (2), then the address
    return (4..7).joinToString(".") { bytes[it].toString() }
}
