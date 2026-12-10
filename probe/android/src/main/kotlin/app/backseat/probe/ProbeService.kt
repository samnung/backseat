package app.backseat.probe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import java.net.Inet4Address
import java.net.Inet6Address

private const val PORT = 8765
private const val SERVICE_NAME = "backseat"
private const val SERVICE_TYPE = "_backseat._tcp"

class ProbeService : Service() {
    private var server: EmbeddedServer<*, *>? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var connectivity: ConnectivityManager
    private lateinit var nsd: NsdManager

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var registeredTxt: Pair<String, String>? = null
    private var wantedTxt: Pair<String, String>? = null
    private var unregistering = false
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ProbeLog.init(this)
        connectivity = getSystemService(ConnectivityManager::class.java)
        nsd = getSystemService(NsdManager::class.java)
        startInForeground()
        acquireLocks()
        startServer()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        connectivity.registerNetworkCallback(request, networkCallback, main)
        ProbeLog.append("service started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        connectivity.unregisterNetworkCallback(networkCallback)
        wantedTxt = null
        syncBonjour()
        server?.stop(100, 500)
        wifiLock?.release()
        wakeLock?.release()
        ProbeLog.append("service stopped")
        super.onDestroy()
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("probe", "Probe", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, "probe")
            .setContentTitle("Backseat probe running")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .build()
        startForeground(1, notification)
    }

    // FULL_HIGH_PERF is deprecated but is the only mode that holds with the screen off.
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        val wifi = getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "backseat:probe").apply { acquire() }
        val power = getSystemService(PowerManager::class.java)
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "backseat:probe").apply { acquire() }
    }

    private fun startServer() {
        try {
            // "::" is dual-stack on Android: it accepts IPv6 and IPv4 clients on the same port.
            server = embeddedServer(CIO, host = "::", port = PORT) {
                intercept(ApplicationCallPipeline.Monitoring) {
                    val remote = call.request.local.remoteAddress.removePrefix("::ffff:")
                    val family = if (remote.contains(':')) "v6" else "v4"
                    ProbeState.lastRequest.value = LastRequest(SystemClock.elapsedRealtime(), remote)
                    ProbeLog.append("request ${call.request.httpMethod.value} ${call.request.path()} from $remote ($family)")
                }
                routing {
                    get("/ping") {
                        val remote = call.request.local.remoteAddress.removePrefix("::ffff:")
                        call.respondText("backseat-probe ok\n$remote")
                    }
                }
            }.start(wait = false)
            ProbeState.serverError.value = null
            ProbeLog.append("http server listening on port $PORT")
        } catch (e: Exception) {
            ProbeState.serverError.value = e.toString()
            ProbeLog.append("http server FAILED: $e")
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            ProbeLog.append("wifi joined")
            ProbeState.wifi.value = ProbeState.wifi.value.copy(connected = true)
        }

        override fun onLost(network: Network) {
            ProbeLog.append("wifi lost")
            ProbeState.wifi.value = WifiInfoState()
            wantedTxt = null
            syncBonjour()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val addresses = linkProperties.linkAddresses.map { it.address }
            val v4 = addresses.filterIsInstance<Inet4Address>().map { it.hostAddress.orEmpty() }
            val v6 = addresses.filterIsInstance<Inet6Address>()
            val linkLocal = v6.filter { it.isLinkLocalAddress }.map { it.bare() }
            val other = v6.filter { !it.isLinkLocalAddress && !it.isLoopbackAddress }.map { it.bare() }
            val gateway = linkProperties.routes
                .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
            ProbeState.wifi.value = WifiInfoState(true, gateway, v4, linkLocal, other)
            ProbeLog.append("addresses: v4=$v4 ll=$linkLocal v6=$other gateway=$gateway")
            wantedTxt = other.joinToString(",") to linkLocal.joinToString(",")
            syncBonjour()
        }
    }

    /** Address without the "%scope" suffix. */
    private fun Inet6Address.bare(): String = hostAddress.orEmpty().substringBefore('%')

    // All Bonjour state below is touched on the main thread only: the network callback is
    // registered with [main], and NSD callbacks (which arrive on an NSD thread) are posted to it.
    private fun syncBonjour() {
        val wanted = wantedTxt
        val current = registrationListener
        if (current != null) {
            if (unregistering) return // onServiceUnregistered calls syncBonjour again
            if (wanted != null && registeredTxt == wanted) return
            unregistering = true
            ProbeLog.append("bonjour unregistering")
            try {
                nsd.unregisterService(current)
            } catch (e: IllegalArgumentException) {
                ProbeLog.append("bonjour unregister error: $e")
                registrationListener = null
                registeredTxt = null
                unregistering = false
                syncBonjour()
            }
            return
        }
        if (wanted == null) return
        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME
            serviceType = SERVICE_TYPE
            port = PORT
            setAttribute("v6", wanted.first)
            setAttribute("ll", wanted.second)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                main.post {
                    ProbeLog.append("bonjour registered as '${info.serviceName}' v6=${wanted.first} ll=${wanted.second}")
                }
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                main.post {
                    ProbeLog.append("bonjour registration failed, error code $errorCode")
                    if (registrationListener === this) {
                        registrationListener = null
                        registeredTxt = null
                    }
                }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                main.post {
                    ProbeLog.append("bonjour unregistered '${info.serviceName}'")
                    if (registrationListener === this) {
                        registrationListener = null
                        registeredTxt = null
                        unregistering = false
                        syncBonjour() // a newer address set may have arrived meanwhile
                    }
                }
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                main.post {
                    ProbeLog.append("bonjour unregistration failed, error code $errorCode")
                    if (registrationListener === this) {
                        registrationListener = null
                        registeredTxt = null
                        unregistering = false
                        syncBonjour()
                    }
                }
            }
        }
        registrationListener = listener
        registeredTxt = wanted
        ProbeLog.append("bonjour registering v6=${wanted.first} ll=${wanted.second}")
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }
}
