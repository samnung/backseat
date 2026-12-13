package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.Codec
import app.backseat.protocol.Paths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.time.Duration
import java.util.Collections
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** The peer rule at the server: a refused peer gets nothing from any route, on a real port. */
class RemoteServerPeerTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val store = FakeStore()
    private val controller = CarController(FakeEngine(), FakeDevice(), store, FakeSource(), camera, scope)
    private val registry = RemoteRegistry(store)
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
    private val port = ServerSocket(0).use { it.localPort }
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    private val logs = Collections.synchronizedList(mutableListOf<String>())
    private val thumbRequests = Collections.synchronizedList(mutableListOf<String>())
    private var server: RemoteServer? = null
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    @After fun tearDown() {
        server?.stop()
        scope.cancel()
    }

    private fun serve(allow: Boolean) {
        server = RemoteServer(
            controller, camera, controller.cameraWatchers,
            thumb = { thumbRequests += it; byteArrayOf(1, 2, 3) },
            registry = registry,
            desk = desk,
            peerAllowed = { asked += it; allow },
            log = { logs += it },
        ).also { it.start(port) }
    }

    private fun get(path: String): HttpResponse<String> =
        http.send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString())

    private fun webSocketOpens(path: String): Boolean = try {
        http.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:$port$path"), object : WebSocket.Listener {}).get(5, TimeUnit.SECONDS).abort()
        true
    } catch (e: ExecutionException) {
        false
    }

    @Test fun aRefusedPeerGetsNothingFromAnyRoute() {
        serve(allow = false)
        desk.open()
        // The rule comes before routing: a path that does not exist is refused the same way.
        for (path in listOf(Paths.PING, Paths.PAIR, Paths.CONTROL, Paths.CAMERA, "/ping", "/nope")) {
            val response = get(path)
            assertEquals(path, 403, response.statusCode())
            assertTrue(path, response.body().isEmpty())
        }
        assertTrue(!webSocketOpens(Paths.PAIR))
        assertTrue(!webSocketOpens(Paths.CONTROL))
        assertTrue(!webSocketOpens(Paths.CAMERA))
        assertNotNull("no exchange was begun", desk.begin())
        assertTrue(thumbRequests.isEmpty())
        assertEquals(0, server!!.controlSockets)
        assertEquals(0, controller.cameraWatchers.count)
        // The rule was asked with the socket's peer address.
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.all { it == "127.0.0.1" || it == "0:0:0:0:0:0:0:1" || it == "::1" })
    }

    @Test fun aRefusedPeerIsLoggedOnce() {
        serve(allow = false)
        repeat(3) { get(Paths.PING) }
        webSocketOpens(Paths.CONTROL)
        assertEquals(logs.toString(), 1, logs.size)
        assertTrue(logs.single(), logs.single().contains(asked.first()))
    }

    @Test fun anAllowedPeerIsServed() {
        serve(allow = true)
        assertEquals(store.playerId, Codec.decodePing(get(Paths.PING).body())?.player)
        assertTrue(webSocketOpens(Paths.CONTROL))
        assertTrue(logs.isEmpty())
    }

    @Test fun theRealRuleLetsLoopbackIn() {
        server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, registry, desk, log = { logs += it })
            .also { it.start(port) }
        assertEquals(store.playerId, Codec.decodePing(get(Paths.PING).body())?.player)
        assertTrue(webSocketOpens(Paths.CONTROL))
        assertTrue(logs.isEmpty())
    }

    @Test fun peerCheckFailingIsARefusal() {
        server = RemoteServer(
            controller, camera, controller.cameraWatchers, thumb = { null }, registry, desk,
            peerAllowed = { throw IllegalStateException("boom") }, log = { logs += it },
        ).also { it.start(port) }
        assertEquals(403, get(Paths.PING).statusCode())
        if (logs.isEmpty()) fail("not logged")
    }
}
