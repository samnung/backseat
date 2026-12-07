package app.carapp.child.server

import app.carapp.child.core.CarController
import app.carapp.child.core.FakeDevice
import app.carapp.child.core.FakeEngine
import app.carapp.child.core.FakeSource
import app.carapp.child.core.FakeStore
import app.carapp.protocol.Codec
import app.carapp.protocol.Command
import app.carapp.protocol.PROTOCOL_VERSION
import app.carapp.protocol.ServerMessage
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.URL

/** Real sockets through Ktor's `testApplication`; the controller runs on a real dispatcher. */
class RemoteServerTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val thumbs = mutableMapOf<String, ByteArray>()
    private val thumbRequests = mutableListOf<String>()

    private val controller = CarController(
        engine = FakeEngine(),
        device = FakeDevice(volume = 5, volumeMax = 15),
        store = FakeStore(),
        source = FakeSource(),
        scope = scope,
    )

    private val server = RemoteServer(controller) { id ->
        synchronized(thumbRequests) { thumbRequests += id }
        thumbs[id]
    }

    @After fun tearDown() = scope.cancel()

    private fun run(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { with(server) { routes() } }
        block()
    }

    private suspend fun ApplicationTestBuilder.remote(): DefaultClientWebSocketSession =
        createClient { install(WebSockets) }.webSocketSession("/control")

    private suspend fun DefaultClientWebSocketSession.next(): ServerMessage = withTimeout(TIMEOUT_MS) {
        val frame = incoming.receive() as Frame.Text
        checkNotNull(Codec.decodeServerMessage(frame.readText()))
    }

    private suspend fun DefaultClientWebSocketSession.nextState() = (next() as ServerMessage.State).state

    /** Reads states until one has [volume]; states in between may have been skipped. */
    private suspend fun DefaultClientWebSocketSession.awaitVolume(volume: Int) {
        while (true) {
            if (nextState().volume == volume) return
        }
    }

    private suspend fun DefaultClientWebSocketSession.send(command: Command) =
        send(Frame.Text(Codec.encode(command)))

    @Test fun pingAnswers() = run {
        val response = client.get("/ping")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("carapp ok", response.bodyAsText())
    }

    @Test fun controlSendsFullStateOnConnect() = run {
        val state = remote().nextState()
        assertEquals(PROTOCOL_VERSION, state.protocolVersion)
        assertEquals(5, state.volume)
    }

    @Test fun commandReachesEveryRemote() = run {
        val a = remote()
        val b = remote()
        a.nextState()
        b.nextState()
        a.send(Command.VolumeStep(1))
        a.awaitVolume(6)
        b.awaitVolume(6)
    }

    @Test fun commandsApplyInArrivalOrder() = run {
        val a = remote()
        val b = remote()
        a.send(Command.VolumeStep(1))
        b.send(Command.VolumeStep(1))
        a.awaitVolume(7)
        b.awaitVolume(7)
    }

    @Test fun badFrameGetsErrorAndSocketSurvives() = run {
        val a = remote()
        a.nextState()
        a.send(Frame.Text("garbage"))
        assertEquals(ServerMessage.Error("bad_message"), a.next())
        a.send(Command.VolumeStep(1))
        a.awaitVolume(6)
    }

    @Test fun wellFormedJsonOfUnknownTypeIsABadMessage() = run {
        val a = remote()
        a.nextState()
        a.send(Frame.Text("""{"type":"Explode"}"""))
        assertEquals(ServerMessage.Error("bad_message"), a.next())
    }

    @Test fun binaryFrameIsIgnoredAndSocketSurvives() = run {
        val a = remote()
        a.nextState()
        a.send(Frame.Binary(true, byteArrayOf(1, 2, 3)))
        a.send(Command.VolumeStep(1))
        // The next message is the new state, not an error.
        assertEquals(6, a.nextState().volume)
    }

    @Test fun badFrameOnOneSocketDoesNotTouchTheOthers() = run {
        val a = remote()
        val b = remote()
        a.nextState()
        b.nextState()
        a.send(Frame.Text("garbage"))
        assertEquals(ServerMessage.Error("bad_message"), a.next())
        b.send(Command.VolumeStep(1))
        b.awaitVolume(6)
        a.awaitVolume(6)
    }

    @Test fun silentRemoteDoesNotBlockOthers() = run {
        remote() // connects and never reads
        val b = remote()
        b.nextState()
        repeat(25) {
            b.send(Command.VolumeStep(1))
            b.send(Command.VolumeStep(-1))
        }
        b.send(Command.VolumeStep(2))
        withTimeout(1_000) { b.awaitVolume(7) }
    }

    @Test fun droppedRemoteIsForgotten() = run {
        val a = remote()
        val b = remote()
        a.nextState()
        b.nextState()
        a.close()
        b.send(Command.VolumeStep(1))
        b.awaitVolume(6)
        // A new remote still gets the current state.
        assertEquals(6, remote().nextState().volume)
    }

    @Test fun libraryListsSections() = run {
        controller.refreshLibrary()
        val response = client.get("/library")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Application.Json, response.contentType()?.withoutParameters())
        val library = checkNotNull(Codec.decodeLibrary(response.bodyAsText()))
        assertEquals(1, library.sections.size)
        assertEquals(3, library.sections.single().videos.size)
    }

    @Test fun thumbServesJpeg() = run {
        thumbs["a"] = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        val response = client.get("/thumb/a")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Image.JPEG, response.contentType()?.withoutParameters())
        assertArrayEquals(thumbs["a"], response.bodyAsBytes())
    }

    @Test fun unknownThumbIs404() = run {
        assertEquals(HttpStatusCode.NotFound, client.get("/thumb/nope").status)
    }

    @Test fun thumbIdWithPathSeparatorsOrDotsIs404AndNeverReachesTheLookup() = run {
        thumbs["a/b"] = byteArrayOf(1)
        thumbs[".."] = byteArrayOf(1)
        for (path in listOf("/thumb/a%2Fb", "/thumb/..", "/thumb/%2E%2E", "/thumb/a%5Cb", "/thumb/..%2F..%2Fetc")) {
            assertEquals(path, HttpStatusCode.NotFound, client.get(path).status)
        }
        assertTrue(synchronized(thumbRequests) { thumbRequests.isEmpty() })
    }

    @Test fun failingThumbLookupIs404AndServerSurvives() {
        val failing = RemoteServer(controller) { throw IllegalStateException("boom") }
        testApplication {
            application { with(failing) { routes() } }
            assertEquals(HttpStatusCode.NotFound, client.get("/thumb/a").status)
            assertEquals("carapp ok", client.get("/ping").bodyAsText())
        }
    }

    @Test fun startServesOnARealPortAndStopReleasesIt() {
        val port = ServerSocket(0).use { it.localPort }
        server.start(port)
        try {
            assertEquals("carapp ok", URL("http://127.0.0.1:$port/ping").readText())
        } finally {
            server.stop()
        }
        ServerSocket(port).close() // the port is free again
    }

    @Test fun startOnABusyPortThrowsAndLeavesTheControllerAlone() {
        ServerSocket(0).use { busy ->
            assertThrows(Exception::class.java) { server.start(busy.localPort) }
        }
        server.stop() // harmless after a failed start
        controller.handle(Command.VolumeStep(1))
        val port = ServerSocket(0).use { it.localPort }
        server.start(port) // and the same instance can start again
        try {
            assertNotNull(URL("http://127.0.0.1:$port/library").readText())
        } finally {
            server.stop()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
