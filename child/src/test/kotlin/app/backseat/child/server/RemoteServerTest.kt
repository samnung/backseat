package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.core.video
import app.backseat.child.pairing.PairedRemote
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.Codec
import app.backseat.protocol.Command
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.Paths
import app.backseat.protocol.PingInfo
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.bytes
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.HandshakeWire
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.RemoteHandshake
import app.backseat.protocol.secure.SystemCrypto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.experimental.xor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import io.ktor.client.engine.cio.CIO as ClientCIO

/** `/v3/ping`, the session handshake and `/v3/control`, through Ktor's `testApplication` and on a real port. */
class RemoteServerTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val thumbs = ConcurrentHashMap<String, ByteArray>()
    private val thumbRequests = CopyOnWriteArrayList<String>()

    private val engine = FakeEngine()
    private val camera = FakeCamera()
    private val store = FakeStore().apply { pin = "1234" }

    private val controller = CarController(
        engine = engine,
        device = FakeDevice(volume = 5, volumeMax = 15),
        store = store,
        source = FakeSource(),
        camera = camera,
        scope = scope,
    )

    private val registry = RemoteRegistry(store)
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })

    /** A remote the player knows. */
    private val pairing: Pairing = registry.pairByHand("A")

    private val thumbLookup: suspend (String) -> ByteArray? = { id ->
        thumbRequests += id
        thumbs[id]
    }

    private fun server(
        controller: CarController = this.controller,
        thumb: suspend (String) -> ByteArray? = thumbLookup,
        pingPeriod: Duration = 5.seconds,
        pingTimeout: Duration = 10.seconds,
        heartbeat: Duration = 2.seconds,
        handshakeTimeout: Duration = 5.seconds,
        registry: RemoteRegistry = this.registry,
        log: (String) -> Unit = {},
    ) = RemoteServer(
        controller, camera, controller.cameraWatchers, thumb, registry, desk,
        pingPeriod = pingPeriod, pingTimeout = pingTimeout, heartbeat = heartbeat, handshakeTimeout = handshakeTimeout, log = log,
    )

    private val server = server()
    private val running = mutableListOf<RemoteServer>()
    private val clients = mutableListOf<HttpClient>()
    private val raw = mutableListOf<Socket>()

    @After fun tearDown() {
        raw.forEach { it.close() }
        clients.forEach { it.close() }
        running.forEach { it.stop() }
        scope.cancel()
    }

    private fun run(block: suspend ApplicationTestBuilder.(TestRemote) -> Unit) = runOn(server, block)

    private fun runOn(server: RemoteServer, block: suspend ApplicationTestBuilder.(TestRemote) -> Unit) = testApplication {
        application { with(server) { routes() } }
        block(TestRemote(createClient { install(WebSockets) }))
    }

    /** [server] on a free real port, and a remote that reaches it through a real client. */
    private fun serveForReal(server: RemoteServer): Pair<Int, TestRemote> {
        val port = freePort()
        server.start(port)
        running += server
        val client = HttpClient(ClientCIO) { install(WebSockets) }.also { clients += it }
        return port to TestRemote(client, "ws://127.0.0.1:$port")
    }

    /** Puts the player to sleep with the camera off: a remote that connects would turn the camera on. */
    private suspend fun asleepWithTheCameraOff(): Int {
        controller.handle(Command.SetSleep(true))
        controller.handle(Command.SetCamera(false))
        eventually("asleep, camera off") { controller.state.value.let { it.sleeping && !it.cameraOn } }
        return camera.starts
    }

    /** Fails if anything called `onRemoteConnected` since [asleepWithTheCameraOff] gave [starts]. */
    private suspend fun assertNoRemoteConnected(starts: Int) {
        controller.refreshLibrary() // applied after everything queued before it
        assertFalse(controller.state.value.cameraOn)
        assertEquals(starts, camera.starts)
    }

    // --- Ping and paths -----------------------------------------------------------------------

    @Test fun pingTellsVersionPlayerAndPairing() = run {
        val closed = client.get(Paths.PING)
        assertEquals(HttpStatusCode.OK, closed.status)
        assertEquals(ContentType.Application.Json, closed.contentType()?.withoutParameters())
        assertEquals(PingInfo(PROTOCOL_VERSION, registry.playerId, pairing = false), Codec.decodePing(closed.bodyAsText()))
        desk.open()
        val open = Codec.decodePing(client.get(Paths.PING).bodyAsText())
        assertEquals(PingInfo(PROTOCOL_VERSION, registry.playerId, pairing = true), open)
    }

    @Test fun oldPathsAreNotFound() = run { remote ->
        for (path in listOf("/ping", "/library", "/thumb/x", "/control", "/camera")) {
            assertEquals(path, HttpStatusCode.NotFound, client.get(path).status)
        }
        for (path in listOf("/control", "/camera")) {
            val opened = try {
                remote.socket(path)
                true
            } catch (_: Exception) {
                false
            }
            assertFalse(path, opened)
        }
        assertTrue(thumbRequests.isEmpty())
    }

    // --- The handshake ------------------------------------------------------------------------

    @Test fun aHandshakeThatFailsOnThePlayerLeavesALine() {
        val broken = FakeStore().apply {
            remotes = object : AbstractList<PairedRemote>() {
                override val size = 1
                override fun get(index: Int): PairedRemote = error("cannot be read")
            }
        }
        val logged = CopyOnWriteArrayList<String>()
        runOn(server(registry = RemoteRegistry(broken), log = { logged += it })) { remote ->
            val control = remote.socket(Paths.CONTROL)
            control.sendBinary(RemoteHandshake(pairing, Channel.Control).hello())
            control.awaitClosed(within = 2.seconds)
        }
        assertEquals(listOf("server: a handshake ended on java.lang.IllegalStateException"), logged)
    }

    @Test fun aSocketWithoutHelloIsSentNothingAndClosedAfterFiveSeconds() = run { remote ->
        val control = remote.socket(Paths.CONTROL)
        val camera = remote.socket(Paths.CAMERA)
        val started = TimeSource.Monotonic.markNow()
        control.awaitClosed(within = 8.seconds)
        camera.awaitClosed(within = 1.seconds)
        val took = started.elapsedNow()
        assertTrue("closed after $took", took > 4.5.seconds && took < 7.seconds)
        assertEquals(0, controller.cameraWatchers.count)
    }

    @Test fun anUnknownRemoteGetsNotPairedAndNoState() = run { remote ->
        val starts = asleepWithTheCameraOff()
        val stranger = Pairing(registry.playerId, PairingWire.newId(), SystemCrypto.random(32))
        val socket = remote.socket(Paths.CONTROL)
        val handshake = RemoteHandshake(stranger, Channel.Control)
        socket.sendBinary(handshake.hello())
        val answer = checkNotNull(socket.nextBinary())
        assertArrayEquals(byteArrayOf(HandshakeWire.NOT_PAIRED.toByte()), answer)
        assertEquals(RemoteHandshake.Result.NotPaired, handshake.receive(answer))
        socket.awaitClosed()
        assertNoRemoteConnected(starts)
    }

    @Test fun aRemoteWithAWrongKeyIsClosedAtReady() = run { remote ->
        val starts = asleepWithTheCameraOff()
        val impostor = Pairing(pairing.playerId, pairing.remoteId, SystemCrypto.random(32))
        val socket = remote.socket(Paths.CONTROL)
        val handshake = RemoteHandshake(impostor, Channel.Control)
        socket.sendBinary(handshake.hello())
        // The id is known, so it gets a Welcome; its Ready, sealed with the wrong key, does not open.
        val established = handshake.receive(checkNotNull(socket.nextBinary())) as RemoteHandshake.Result.Established
        socket.sendBinary(established.ready)
        socket.awaitClosed()
        assertNoRemoteConnected(starts)
    }

    @Test fun aReplayedHandshakeIsRefused() = run { remote ->
        // A genuine session, recorded by someone on the network.
        val genuine = remote.socket(Paths.CONTROL)
        val handshake = RemoteHandshake(pairing, Channel.Control)
        val hello = handshake.hello()
        genuine.sendBinary(hello)
        val established = handshake.receive(checkNotNull(genuine.nextBinary())) as RemoteHandshake.Result.Established
        genuine.sendBinary(established.ready)
        assertNotNull("the genuine remote gets its state", genuine.nextBinary())
        val starts = asleepWithTheCameraOff()

        // The same Hello and Ready on a new socket: the Welcome is new, so the old Ready does not open.
        val replay = remote.socket(Paths.CONTROL)
        replay.sendBinary(hello)
        assertEquals(HandshakeWire.WELCOME, checkNotNull(replay.nextBinary())[0].toInt())
        replay.sendBinary(established.ready)
        replay.awaitClosed()

        // A second Hello on one socket is not a new start either.
        val twice = remote.socket(Paths.CONTROL)
        twice.sendBinary(hello)
        checkNotNull(twice.nextBinary())
        twice.sendBinary(hello)
        twice.awaitClosed()
        assertNoRemoteConnected(starts)
    }

    @Test fun aGarbageFirstFrameClosesTheSocket() = run { remote ->
        val starts = asleepWithTheCameraOff()
        for (path in listOf(Paths.CONTROL, Paths.CAMERA)) {
            // Neither Hello nor Ready: random bytes, then a Hello's type byte with a wrong length, then text.
            val random = remote.socket(path)
            random.sendBinary(SystemCrypto.random(49))
            random.awaitClosed()
            val short = remote.socket(path)
            short.sendBinary(byteArrayOf(HandshakeWire.HELLO.toByte()) + pairing.remoteId.encodeToByteArray())
            short.awaitClosed()
            val text = remote.socket(path)
            text.send(Frame.Text("hello"))
            text.awaitClosed()
        }
        assertEquals(0, controller.cameraWatchers.count)
        assertNoRemoteConnected(starts)
    }

    @Test fun aRemoteRemovedDuringItsHandshakeGetsNoSession() = run { remote ->
        val starts = asleepWithTheCameraOff()
        val sockets = listOf(Paths.CONTROL to Channel.Control, Paths.CAMERA to Channel.Camera).map { (path, channel) ->
            val socket = remote.socket(path)
            val handshake = RemoteHandshake(pairing, channel)
            socket.sendBinary(handshake.hello())
            socket to handshake.receive(checkNotNull(socket.nextBinary())) as RemoteHandshake.Result.Established
        }
        // Welcomed, then removed before its Ready arrives: the Ready is genuine, but too late.
        registry.remove(pairing.remoteId)
        for ((socket, established) in sockets) {
            socket.sendBinary(established.ready)
            socket.awaitClosed()
        }
        assertEquals(0, controller.cameraWatchers.count)
        assertNoRemoteConnected(starts)
    }

    @Test fun aNinthSocketInHandshakeIsRefused() = run { remote ->
        val waiting = List(8) { remote.socket(Paths.CONTROL) }
        eventually("eight sockets in their handshake") { server.controlSockets == 8 }
        // The limit is for both paths together; the ninth, a paired remote, is closed before it is read:
        // no Welcome, no watcher.
        remote.expectRefused(Paths.CAMERA, RemoteHandshake(pairing, Channel.Camera).hello())
        assertEquals(0, controller.cameraWatchers.count)
        // The eight keep their places.
        delay(QUIET)
        assertEquals(8, server.controlSockets)
        assertTrue(waiting.first().staysQuiet())
        // One of the eight leaves: there is room for one again.
        waiting.first().close()
        eventually("the first handshake ended") { server.controlSockets == 7 }
        remote.control(pairing).nextState()
    }

    // --- Inside the session -------------------------------------------------------------------

    @Test fun aPairedRemoteGetsStateAndItsCommandsWork() = run { remote ->
        val link = remote.control(pairing)
        val first = link.nextState()
        assertEquals(PROTOCOL_VERSION, first.protocolVersion)
        assertEquals(5, first.volume)
        link.send(Request.Cmd(Command.VolumeStep(1)))
        link.awaitVolume(6)
        assertEquals(0, link.unopened)
    }

    @Test fun commandReachesEveryRemote() = run { remote ->
        val a = remote.control(pairing)
        val b = remote.control(registry.pairByHand("B"))
        a.nextState()
        b.nextState()
        a.send(Request.Cmd(Command.VolumeStep(1)))
        a.awaitVolume(6)
        b.awaitVolume(6)
    }

    @Test fun commandsApplyInArrivalOrder() = run { remote ->
        val a = remote.control(pairing)
        val b = remote.control(pairing)
        a.send(Request.Cmd(Command.VolumeStep(1)))
        b.send(Request.Cmd(Command.VolumeStep(1)))
        a.awaitVolume(7)
        b.awaitVolume(7)
    }

    @Test fun commandsOnOneSocketApplyInOrderAndTheLastWins() = run { remote ->
        controller.refreshLibrary()
        val a = remote.control(pairing)
        a.nextState()
        a.send(Request.Cmd(Command.PlayVideo("a")))
        a.send(Request.Cmd(Command.SeekTo(10_000)))
        a.send(Request.Cmd(Command.SeekTo(20_000)))
        a.send(Request.Cmd(Command.SeekTo(30_000)))
        do {
            val position = a.nextState().positionMs
        } while (position != 30_000L)
        assertEquals(listOf(10_000L, 20_000L, 30_000L), engine.seeks.toList())
    }

    @Test fun libraryAndThumbnailsComeInsideTheSession() = run { remote ->
        controller.refreshLibrary()
        thumbs["a"] = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        val link = remote.control(pairing)
        link.send(Request.GetLibrary)
        link.send(Request.GetThumb("a"))
        val library = (link.nextReply() as Reply.Library).library
        assertEquals(1, library.sections.size)
        assertEquals(3, library.sections.single().videos.size)
        val thumb = link.nextReply() as Reply.Thumb
        assertEquals("a", thumb.videoId)
        assertArrayEquals(thumbs["a"], thumb.bytes())
        assertEquals(0, link.unopened)
    }

    @Test fun aMissingThumbnailIsNull() = run { remote ->
        val link = remote.control(pairing)
        link.send(Request.GetThumb("nope"))
        assertEquals(Reply.Thumb("nope", null), link.nextReply())
        assertEquals(listOf("nope"), thumbRequests.toList())
    }

    @Test fun aBadThumbnailIdIsNull() = run { remote ->
        thumbs["../x"] = byteArrayOf(1)
        thumbs["a/b"] = byteArrayOf(1)
        val link = remote.control(pairing)
        for (id in listOf("../x", "..", "a/b", "a\\b", "")) {
            link.send(Request.GetThumb(id))
            assertEquals(id, Reply.Thumb(id, null), link.nextReply())
        }
        assertTrue("never reached the lookup: $thumbRequests", thumbRequests.isEmpty())
    }

    @Test fun aFailingThumbnailLookupIsNullAndTheLinkStays() {
        val failing = server(thumb = { throw IllegalStateException("boom") })
        testApplication {
            application { with(failing) { routes() } }
            val link = TestRemote(createClient { install(WebSockets) }).control(pairing)
            link.send(Request.GetThumb("a"))
            assertEquals(Reply.Thumb("a", null), link.nextReply())
            link.send(Request.Cmd(Command.VolumeStep(1)))
            link.awaitVolume(6)
        }
    }

    @Test fun notARequestIsAnsweredWithBadMessage() = run { remote ->
        val link = remote.control(pairing)
        link.nextState()
        link.sendSealed("garbage".toByteArray())
        assertEquals(Reply.Error(Reply.Error.BAD_MESSAGE), link.nextReply())
        link.sendSealed("""{"type":"Explode"}""".toByteArray())
        assertEquals(Reply.Error(Reply.Error.BAD_MESSAGE), link.nextReply())
        // The link stays.
        link.send(Request.Cmd(Command.VolumeStep(1)))
        link.awaitVolume(6)
    }

    @Test fun aBadMessageOnOneSocketDoesNotTouchTheOthers() = run { remote ->
        val a = remote.control(pairing)
        val b = remote.control(pairing)
        a.nextState()
        b.nextState()
        a.sendSealed("garbage".toByteArray())
        assertEquals(Reply.Error(Reply.Error.BAD_MESSAGE), a.nextReply())
        b.send(Request.Cmd(Command.VolumeStep(1)))
        b.awaitVolume(6)
        a.awaitVolume(6)
    }

    @Test fun aTamperedFrameClosesTheSocket() = run { remote ->
        val link = remote.control(pairing)
        link.nextState()
        val sealed = link.seal(Codec.encode(Request.Cmd(Command.VolumeStep(1))))
        sealed[0] = sealed[0] xor 1
        link.sendRaw(Frame.Binary(true, sealed))
        link.awaitClosed()
        controller.refreshLibrary() // anything the frame did would be applied by now
        assertEquals(5, controller.state.value.volume)
        assertNull("no answer, sealed or not", link.replies.tryReceive().getOrNull())
    }

    @Test fun aReplayedFrameClosesTheSocket() = run { remote ->
        val link = remote.control(pairing)
        link.nextState()
        val sealed = link.seal(Codec.encode(Request.Cmd(Command.VolumeStep(1))))
        link.sendRaw(Frame.Binary(true, sealed))
        link.awaitVolume(6)
        link.sendRaw(Frame.Binary(true, sealed))
        link.awaitClosed()
        controller.refreshLibrary()
        assertEquals(6, controller.state.value.volume)
    }

    @Test fun aTextFrameClosesTheSocket() = run { remote ->
        val link = remote.control(pairing)
        link.nextState()
        link.sendRaw(Frame.Text("""{"type":"Cmd","command":{"type":"VolumeStep","delta":1}}"""))
        link.awaitClosed()
        controller.refreshLibrary()
        assertEquals(5, controller.state.value.volume)
        assertNull(link.replies.tryReceive().getOrNull())
    }

    /** Review Focus 1: two senders on one socket, a state and a reply at the same moment. */
    @Test fun statesAndThumbnailsAtTheSameTimeKeepTheLink() = run { remote ->
        thumbs["a"] = ByteArray(20_000) { it.toByte() }
        val link = remote.control(pairing)
        link.nextState()
        val changes = scope.launch {
            repeat(200) { i ->
                controller.handle(Command.VolumeStep(if (i % 2 == 0) 1 else -1))
                if (i % 4 == 0) delay(1)
            }
        }
        repeat(50) {
            link.send(Request.GetThumb("a"))
            assertArrayEquals(thumbs["a"], (link.nextReply() as Reply.Thumb).bytes())
        }
        withTimeout(WAIT) { changes.join() }
        assertEquals("every message opened", 0, link.unopened)
        assertFalse(link.isClosed)
        link.send(Request.Cmd(Command.VolumeStep(1)))
        link.awaitVolume(6)
        assertEquals(0, link.unopened)
    }

    @Test fun aSlowThumbnailDoesNotHoldUpStates() {
        val release = CompletableDeferred<Unit>()
        val slow = server(thumb = { release.await(); null })
        testApplication {
            application { with(slow) { routes() } }
            val link = TestRemote(createClient { install(WebSockets) }).control(pairing)
            link.nextState()
            link.send(Request.GetThumb("a"))
            link.send(Request.Cmd(Command.VolumeStep(1)))
            link.awaitVolume(6)
            release.complete(Unit)
            assertEquals(Reply.Thumb("a", null), link.nextReply())
        }
    }

    @Test fun requestsBeyondTheQueueAreDropped() {
        val release = CompletableDeferred<Unit>()
        val slow = server(thumb = { release.await(); null })
        testApplication {
            application { with(slow) { routes() } }
            val link = TestRemote(createClient { install(WebSockets) }).control(pairing)
            link.nextState()
            repeat(20) { link.send(Request.GetThumb("v$it")) }
            // A command after them is read, so all twenty were read too.
            link.send(Request.Cmd(Command.VolumeStep(1)))
            link.awaitVolume(6)
            release.complete(Unit)
            // One in the worker and eight in the queue are answered, in order; the rest are dropped.
            val answered = List(9) { (link.nextReply() as Reply.Thumb).videoId }
            assertEquals((0..8).map { "v$it" }, answered)
            delay(QUIET)
            assertNull(link.replies.tryReceive().getOrNull())
            assertFalse(link.isClosed)
        }
    }

    // --- Cut off ------------------------------------------------------------------------------

    /** No heartbeat and no state change: after the first state, a socket is sent nothing unless asked. */
    private val quiet = server(heartbeat = 1.hours)

    @Test fun aRemovedRemoteIsCutOffAtOnce() = runOn(quiet) { remote ->
        val other = registry.pairByHand("B")
        val control = remote.control(pairing)
        val camera = remote.camera(pairing)
        val stays = remote.control(other)
        control.nextState()
        stays.nextState()
        eventually("A watches the camera") { controller.cameraWatchers.count == 1 }
        delay(QUIET)
        assertNull("nothing in flight", control.states.tryReceive().getOrNull())
        registry.remove(pairing.remoteId)
        control.awaitClosed(within = 1.seconds)
        camera.awaitClosed(within = 1.seconds)
        // Nothing reached it after the removal.
        assertNull(control.states.tryReceive().getOrNull())
        assertNull(control.replies.tryReceive().getOrNull())
        assertEquals(0, control.unopened)
        assertNull(camera.frames.tryReceive().getOrNull())
        eventually("A's camera socket left") { controller.cameraWatchers.count == 0 }
        stays.send(Request.Cmd(Command.VolumeStep(1)))
        stays.awaitVolume(6)
        // And it cannot come back without pairing again.
        val again = remote.socket(Paths.CONTROL)
        val handshake = RemoteHandshake(pairing, Channel.Control)
        again.sendBinary(handshake.hello())
        assertEquals(RemoteHandshake.Result.NotPaired, handshake.receive(checkNotNull(again.nextBinary())))
    }

    @Test fun forgetAllCutsEveryRemoteOff() = run { remote ->
        val a = remote.control(pairing)
        val b = remote.control(registry.pairByHand("B"))
        val camera = remote.camera(pairing)
        a.nextState()
        b.nextState()
        registry.removeAll()
        a.awaitClosed(within = 1.seconds)
        b.awaitClosed(within = 1.seconds)
        camera.awaitClosed(within = 1.seconds)
        eventually("no control socket left") { server.controlSockets == 0 }
    }

    @Test fun aRemotePairedAgainWithANewKeyIsCutOff() = runOn(quiet) { remote ->
        val control = remote.control(pairing)
        val camera = remote.camera(pairing)
        control.nextState()
        eventually("it watches the camera") { controller.cameraWatchers.count == 1 }
        // The same id with a new key: sessions made from the old key end.
        val newKey = SystemCrypto.random(32)
        registry.add(pairing.remoteId, "A", newKey)
        control.awaitClosed(within = 1.seconds)
        camera.awaitClosed(within = 1.seconds)
        assertNull(control.states.tryReceive().getOrNull())
        eventually("its camera socket left") { controller.cameraWatchers.count == 0 }
        // The new pairing works, the old one does not.
        assertEquals(5, remote.control(Pairing(pairing.playerId, pairing.remoteId, newKey)).nextState().volume)
        val old = remote.socket(Paths.CONTROL)
        val handshake = RemoteHandshake(pairing, Channel.Control)
        old.sendBinary(handshake.hello())
        val established = handshake.receive(checkNotNull(old.nextBinary())) as RemoteHandshake.Result.Established
        old.sendBinary(established.ready)
        old.awaitClosed()
    }

    // --- Sockets come and go ------------------------------------------------------------------

    @Test fun silentRemoteDoesNotBlockOthers() = run { remote ->
        remote.open(Paths.CONTROL, pairing) // a session that never reads
        val b = remote.control(pairing)
        b.nextState()
        repeat(25) {
            b.send(Request.Cmd(Command.VolumeStep(1)))
            b.send(Request.Cmd(Command.VolumeStep(-1)))
        }
        b.send(Request.Cmd(Command.VolumeStep(2)))
        withTimeout(1_000) { b.awaitVolume(7) }
    }

    @Test fun droppedRemoteIsForgotten() = run { remote ->
        val a = remote.control(pairing)
        val b = remote.control(pairing)
        a.nextState()
        b.nextState()
        a.close()
        b.send(Request.Cmd(Command.VolumeStep(1)))
        b.awaitVolume(6)
        // A new remote still gets the current state.
        assertEquals(6, remote.control(pairing).nextState().volume)
    }

    @Test fun everySocketHasOneSenderAndItEndsWithTheSocket() = run { remote ->
        assertEquals(0, server.controlSockets)
        val a = remote.control(pairing)
        val b = remote.control(pairing)
        a.nextState()
        b.nextState()
        eventually("two senders") { server.controlSockets == 2 }
        a.close()
        eventually("A's sender cancelled") { server.controlSockets == 1 }
        repeat(5) { remote.control(pairing).apply { nextState(); close() } } // reconnecting remotes
        eventually("only B's sender left") { server.controlSockets == 1 }
    }

    // --- A real port --------------------------------------------------------------------------

    @Test fun startServesOnARealPortAndStopReleasesIt() {
        val port = freePort()
        server.start(port)
        try {
            assertEquals(registry.playerId, Codec.decodePing(URL("http://127.0.0.1:$port${Paths.PING}").readText())?.player)
        } finally {
            server.stop()
        }
        runBlocking {
            eventually("the port is free again") {
                try {
                    ServerSocket(port).close()
                    true
                } catch (_: java.io.IOException) {
                    false
                }
            }
        }
    }

    @Test fun startOnABusyPortThrowsAndLeavesTheControllerAlone() {
        ServerSocket(0).use { busy ->
            assertThrows(Exception::class.java) { server.start(busy.localPort) }
        }
        server.stop() // harmless after a failed start
        controller.handle(Command.VolumeStep(1))
        val port = freePort()
        server.start(port) // and the same instance can start again
        try {
            assertNotNull(Codec.decodePing(URL("http://127.0.0.1:$port${Paths.PING}").readText()))
        } finally {
            server.stop()
        }
    }

    /** A controller playing a video with a 4 KB title, so that every state is big and a few thousand fill any socket buffer. */
    private fun bigStateController(): CarController {
        val big = CarController(
            engine = FakeEngine(),
            device = FakeDevice(volume = 5, volumeMax = 15),
            store = FakeStore(),
            source = FakeSource(listOf(video("a").copy(displayName = "t".repeat(4_000) + ".mp4"))),
            camera = camera,
            scope = scope,
        )
        runBlocking { big.refreshLibrary() }
        return big
    }

    @Test fun remoteThatNeverReadsDoesNotDelayOthers() = runBlocking<Unit> {
        val real = server(controller = bigStateController())
        val (port, remote) = serveForReal(real)
        raw += silentRemote(port, Paths.CONTROL, pairing)
        val healthy = remote.control(pairing)
        healthy.awaitVolume(5)
        eventually("both senders") { real.controlSockets == 2 }
        healthy.send(Request.Cmd(Command.PlayVideo("a")))
        // About 10000 states of 4 KB each: far more than the silent socket's buffers hold.
        repeat(5_000) {
            healthy.send(Request.Cmd(Command.VolumeStep(1)))
            healthy.send(Request.Cmd(Command.VolumeStep(-1)))
        }
        healthy.send(Request.Cmd(Command.VolumeStep(2)))
        healthy.awaitVolume(7)
        assertEquals(2, real.controlSockets) // the silent one is still connected, and still just waiting
    }

    @Test fun remoteThatStopsAnsweringPingsIsDroppedAndOthersKeepWorking() = runBlocking<Unit> {
        val real = server(pingPeriod = 100.milliseconds, pingTimeout = 300.milliseconds)
        val (port, remote) = serveForReal(real)
        raw += silentRemote(port, Paths.CONTROL, pairing)
        val healthy = remote.control(pairing)
        healthy.awaitVolume(5)
        eventually("the silent remote is dropped") { real.controlSockets == 1 }
        assertFalse(healthy.isClosed)
        healthy.send(Request.Cmd(Command.VolumeStep(1)))
        healthy.awaitVolume(6)
        assertFalse(healthy.isClosed)
    }

    @Test fun aSilentSocketIsDisconnectedWhenItsHandshakeRunsOut() {
        val (port, _) = serveForReal(server(handshakeTimeout = 300.milliseconds))
        // It never answers the close frame either: the connection itself goes.
        val socket = upgradedSocket(port, Paths.CONTROL).also { raw += it }
        socket.awaitDisconnected(within = 3.seconds)
    }

    @Test fun aRemovedRemoteThatNeverReadsIsDisconnected() = runBlocking<Unit> {
        val real = server()
        val (port, _) = serveForReal(real)
        val socket = silentRemote(port, Paths.CONTROL, pairing).also { raw += it }
        eventually("its session runs") { real.controlSockets == 1 }
        registry.remove(pairing.remoteId)
        socket.awaitDisconnected(within = 3.seconds)
        eventually("its handler ended") { real.controlSockets == 0 }
    }

    @Test fun quietSocketGetsTheSameStateAgainEveryHeartbeat() = runBlocking<Unit> {
        val (_, remote) = serveForReal(server(heartbeat = 100.milliseconds))
        val link = remote.control(pairing)
        val times = mutableListOf<Long>()
        val states = List(5) {
            link.nextState().also { times += System.nanoTime() }
        }
        assertEquals("every frame is the same State", 1, states.toSet().size)
        assertEquals(5, states[0].volume)
        // Frames 2..5 are heartbeats: about 100 ms apart, never back to back.
        times.zipWithNext { a, b -> (b - a) / 1_000_000 }.forEach { assertTrue("gap $it ms", it in 60..400) }
    }

    @Test fun noHeartbeatWhileStatesKeepChanging() = runBlocking<Unit> {
        // 300 ms heartbeat, a change every 40 ms: a heartbeat that fired regardless of changes would
        // add duplicates over the 8 steps (about 320 ms), while a pause of a busy test machine would
        // need to pass 260 ms to add one by itself.
        val (_, remote) = serveForReal(server(heartbeat = 300.milliseconds))
        val link = remote.control(pairing)
        val steps = 8
        val frames = mutableListOf<Int>() // the volume of every State frame, in arrival order
        fun drain() {
            while (true) frames += (link.states.tryReceive().getOrNull() ?: return).volume
        }
        frames += link.nextState().volume // the first frame, however long the connection took
        repeat(steps) {
            link.send(Request.Cmd(Command.VolumeStep(1)))
            val until = System.nanoTime() + 40_000_000L
            while (System.nanoTime() < until) {
                delay(1)
                drain()
            }
        }
        delay(30)
        drain()
        assertEquals(5, frames.first())
        assertEquals(5 + steps, frames.last())
        // Every frame is a distinct state: no repeats at all while the state kept changing.
        assertEquals("frames $frames", frames.distinct().size, frames.size)
        assertTrue("frames $frames", frames.size <= steps + 1)
    }
}

/** Polls [condition] until it holds; fails after [WAIT]. */
suspend fun eventually(what: String, condition: () -> Boolean) {
    val deadline = TimeSource.Monotonic.markNow() + WAIT
    while (!condition()) {
        if (deadline.hasPassedNow()) fail("timed out waiting for: $what")
        delay(5)
    }
}
