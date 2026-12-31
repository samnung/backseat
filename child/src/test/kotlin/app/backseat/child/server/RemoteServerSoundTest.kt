package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSound
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.Paths
import app.backseat.protocol.SoundFormat
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.RemoteHandshake
import app.backseat.protocol.secure.SEAL_TAG_BYTES
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.Socket
import io.ktor.client.engine.cio.CIO as ClientCIO

/** `/v3/audio` on a real port, with a fake microphone. */
class RemoteServerSoundTest {

    // A hang fails the test instead of the run.
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sound = FakeSound()
    private val camera = FakeCamera()
    private val store = FakeStore().apply { pin = "1234" }
    private val registry = RemoteRegistry(store)
    private val desk = PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 })
    private val pairing: Pairing = registry.pairByHand()
    private val port = freePort()
    private val client = HttpClient(ClientCIO) { install(WebSockets) }
    private val remote = TestRemote(client, "ws://127.0.0.1:$port")
    private val controller = CarController(FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), store, FakeSource(), camera, scope)
    private val server = RemoteServer(
        controller, camera, controller.cameraWatchers, thumb = { null }, registry = registry, desk = desk, sound = sound,
    ).also { it.start(port) }
    private val raw = mutableListOf<Socket>()

    @After fun tearDown() {
        raw.forEach { it.close() }
        client.close()
        server.stop()
        scope.cancel()
    }

    private fun chunk(of: Int) = ByteArray(SoundFormat.CHUNK_BYTES) { of.toByte() }

    @Test fun everyListenerGetsTheSoundSealedAndInOrder() = runBlocking<Unit> {
        val a = remote.audio(pairing)
        val b = remote.audio(pairing)
        eventually("both sockets listen") { sound.listeners == 2 }
        repeat(5) { sound.emit(chunk(it)) }
        for (peer in listOf(a, b)) {
            repeat(5) { assertArrayEquals(chunk(it), peer.nextFrame()) }
            assertEquals(List(5) { SoundFormat.CHUNK_BYTES + SEAL_TAG_BYTES }, peer.sealedSizes.toList())
            assertEquals(0, peer.unopened)
        }
    }

    @Test fun theMicrophoneIsListenedToOnlyFromReadyToTheEndOfTheSocket() = runBlocking<Unit> {
        val socket = remote.socket(Paths.AUDIO)
        val handshake = RemoteHandshake(pairing, Channel.Audio)
        socket.sendBinary(handshake.hello())
        val established = handshake.receive(checkNotNull(socket.nextBinary())) as RemoteHandshake.Result.Established
        assertTrue("nothing before Ready", socket.staysQuiet())
        assertEquals(0, sound.listeners)
        socket.sendBinary(established.ready)
        eventually("the socket listens") { sound.listeners == 1 }
        socket.cancel() // the connection just goes
        eventually("nobody listens") { sound.listeners == 0 }
        val again = remote.audio(pairing)
        eventually("the next one listens") { sound.listeners == 1 }
        again.close()
        eventually("nobody listens again") { sound.listeners == 0 }
    }

    @Test fun aRemoteThatIsNotPairedHearsNothing() = runBlocking<Unit> {
        val stranger = Pairing(pairing.playerId, "0123456789abcdef", ByteArray(32) { 1 })
        val socket = remote.socket(Paths.AUDIO)
        val handshake = RemoteHandshake(stranger, Channel.Audio)
        socket.sendBinary(handshake.hello())
        assertFalse(handshake.receive(checkNotNull(socket.nextBinary())) is RemoteHandshake.Result.Established)
        socket.awaitClosed()
        assertEquals(0, sound.listeners)
    }

    @Test fun aCameraSessionDoesNotOpenTheSoundSocket() = runBlocking<Unit> {
        val socket = remote.socket(Paths.AUDIO)
        val handshake = RemoteHandshake(pairing, Channel.Camera)
        socket.sendBinary(handshake.hello())
        val answer = socket.nextBinary()
        if (answer != null) (handshake.receive(answer) as? RemoteHandshake.Result.Established)?.let { socket.sendBinary(it.ready) }
        socket.drainUntilClosed()
        assertEquals(0, sound.listeners)
    }

    @Test fun removingTheRemoteEndsItsSoundAtOnce() = runBlocking<Unit> {
        val peer = remote.audio(pairing)
        eventually("the socket listens") { sound.listeners == 1 }
        registry.remove(pairing.remoteId)
        peer.awaitClosed()
        eventually("nobody listens") { sound.listeners == 0 }
    }

    @Test fun listeningDoesNotCountAsWatchingTheCamera() = runBlocking<Unit> {
        remote.audio(pairing)
        eventually("the socket listens") { sound.listeners == 1 }
        delay(QUIET)
        assertEquals(0, controller.cameraWatchers.count)
    }

    @Test fun aListenerThatNeverReadsDoesNotDelayOthers() = runBlocking<Unit> {
        raw += silentRemote(port, Paths.AUDIO, pairing)
        val healthy = remote.audio(pairing)
        eventually("both listen") { sound.listeners == 2 }
        // Far more than the silent socket's buffers hold.
        repeat(5_000) { i ->
            sound.emit(ByteArray(SoundFormat.MAX_CHUNK_BYTES) { (i % 100).toByte() })
            if (i % 20 == 0) delay(1)
        }
        val last = byteArrayOf(-1, -2)
        sound.emit(last)
        while (!healthy.nextFrame().contentEquals(last)) continue
        assertEquals(0, healthy.unopened)
    }
}
