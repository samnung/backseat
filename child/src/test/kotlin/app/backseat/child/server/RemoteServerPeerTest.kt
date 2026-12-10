package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val camera = FakeCamera()
    private val controller = CarController(FakeEngine(), FakeDevice(), FakeStore(), FakeSource(), camera, scope)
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
        for (path in listOf("/ping", "/library", "/thumb/a")) {
            val response = get(path)
            assertEquals(path, 403, response.statusCode())
            assertTrue(path, response.body().isEmpty())
        }
        assertTrue(!webSocketOpens("/control"))
        assertTrue(!webSocketOpens("/camera"))
        assertTrue(thumbRequests.isEmpty())
        assertEquals(0, server!!.controlSockets)
        assertEquals(0, controller.cameraWatchers.count)
        // The rule was asked with the socket's peer address.
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.all { it == "127.0.0.1" || it == "0:0:0:0:0:0:0:1" || it == "::1" })
    }

    @Test fun aRefusedPeerIsLoggedOnce() {
        serve(allow = false)
        repeat(3) { get("/ping") }
        webSocketOpens("/control")
        assertEquals(logs.toString(), 1, logs.size)
        assertTrue(logs.single(), logs.single().contains(asked.first()))
    }

    @Test fun anAllowedPeerIsServed() {
        serve(allow = true)
        assertEquals("backseat ok", get("/ping").body())
        assertTrue(webSocketOpens("/control"))
        assertTrue(logs.isEmpty())
    }

    @Test fun theRealRuleLetsLoopbackIn() {
        server = RemoteServer(controller, camera, controller.cameraWatchers, thumb = { null }, log = { logs += it }).also { it.start(port) }
        assertEquals("backseat ok", get("/ping").body())
        assertTrue(webSocketOpens("/control"))
        assertTrue(logs.isEmpty())
    }

    @Test fun peerCheckFailingIsARefusal() {
        server = RemoteServer(
            controller, camera, controller.cameraWatchers, thumb = { null },
            peerAllowed = { throw IllegalStateException("boom") }, log = { logs += it },
        ).also { it.start(port) }
        assertEquals(403, get("/ping").statusCode())
        if (logs.isEmpty()) fail("not logged")
    }
}
