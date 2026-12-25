package app.backseat.child.server

import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.Codec
import app.backseat.protocol.Paths
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.RemoteHandshake
import app.backseat.protocol.secure.RemotePairing
import app.backseat.protocol.secure.SecureSession
import app.backseat.protocol.secure.SystemCrypto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel as Queue

/** How long a test waits for something that should come; a failure fails instead of hanging. */
val WAIT: Duration = 5.seconds

/** How long a test waits to see that something does not come. */
val QUIET: Duration = 200.milliseconds

/**
 * A remote for the server's tests, built from the protocol's own machines: it pairs over `/v3/pair`
 * and opens sessions on `/v3/control`, `/v3/camera` and `/v3/audio`. [client] has WebSockets installed; it is the
 * test application's (paths alone), or a real one with [base] set to `ws://127.0.0.1:port`.
 */
class TestRemote(private val client: HttpClient, private val base: String = "") {

    /** A plain socket on [path]: nothing sent, nothing read. */
    suspend fun socket(path: String): DefaultClientWebSocketSession = client.webSocketSession(base + path)

    /**
     * Runs one pairing exchange with [code] to its end, then waits for the player to close the socket:
     * when this returns the player has taken the last message (the remote is in the registry, or the
     * code is spent).
     */
    suspend fun pair(code: String, name: String = "Test"): RemotePairing.Step {
        val socket = socket(Paths.PAIR)
        try {
            val remote = RemotePairing(code, name)
            socket.sendBinary(remote.start())
            while (true) {
                val message = socket.nextBinary() ?: throw AssertionError("the player closed the pairing socket mid-exchange")
                when (val step = remote.receive(message)) {
                    is RemotePairing.Step.Send -> step.messages.forEach { socket.sendBinary(it) }
                    is RemotePairing.Step.Paired -> {
                        step.messages.forEach { socket.sendBinary(it) }
                        socket.awaitClosed()
                        return step
                    }
                    is RemotePairing.Step.Failed -> {
                        step.messages.forEach { socket.sendBinary(it) }
                        socket.drainUntilClosed()
                        return step
                    }
                }
            }
        } finally {
            socket.close()
        }
    }

    /** A socket on [path] whose handshake for [pairing] went through, Ready sent. Nothing reads it yet. */
    suspend fun open(path: String, pairing: Pairing): Opened {
        val channel = channelOf(path)
        val socket = socket(path)
        val handshake = RemoteHandshake(pairing, channel)
        socket.sendBinary(handshake.hello())
        val answer = socket.nextBinary() ?: throw AssertionError("closed before Welcome")
        val result = handshake.receive(answer)
        val established = result as? RemoteHandshake.Result.Established ?: throw AssertionError("no Welcome: $result")
        socket.sendBinary(established.ready)
        return Opened(socket, established.session)
    }

    class Opened(val socket: DefaultClientWebSocketSession, val session: SecureSession)

    /**
     * Opens [path] and sends [first] on a socket the player refuses before reading it. The refusal
     * shows wherever the race puts it: the socket fails to open, the send fails on a socket already
     * gone, or the socket closes after it. Any of these passes; a frame from the player fails.
     */
    suspend fun expectRefused(path: String, first: ByteArray, within: Duration = 1.seconds) {
        val socket = try {
            socket(path)
        } catch (e: Exception) {
            if (!e.isGone()) throw e
            currentCoroutineContext().ensureActive() // the test itself was not cancelled
            return
        }
        try {
            socket.sendBinary(first)
        } catch (e: Exception) {
            if (!e.isGone()) throw e
            currentCoroutineContext().ensureActive()
        }
        socket.awaitClosed(within)
    }

    // What a socket the other side ended throws: its channels were cancelled or closed, or the connection went.
    private fun Exception.isGone(): Boolean =
        this is CancellationException || this is ClosedSendChannelException ||
            this is ClosedReceiveChannelException || this is IOException

    suspend fun control(pairing: Pairing): TestLink = open(Paths.CONTROL, pairing).let { TestLink(it.socket, it.session) }

    suspend fun camera(pairing: Pairing): TestCamera = open(Paths.CAMERA, pairing).let { TestCamera(it.socket, it.session) }

    /** A `/v3/audio` session: its frames are pieces of sound. */
    suspend fun audio(pairing: Pairing): TestCamera = open(Paths.AUDIO, pairing).let { TestCamera(it.socket, it.session) }
}

/** The session channel a socket on [path] uses. */
private fun channelOf(path: String): Channel = when (path) {
    Paths.CAMERA -> Channel.Camera
    Paths.AUDIO -> Channel.Audio
    else -> Channel.Control
}

/** Reads every frame of a session socket and opens it; counts what does not open. Ends with the socket. */
abstract class SealedReader(val socket: DefaultClientWebSocketSession, private val session: SecureSession) {
    /** Frames that were not binary, did not open, or did not decode: none on a healthy link. */
    @Volatile var unopened = 0
        private set
    private val ended = CompletableDeferred<Unit>()
    private val sendLock = Mutex()

    val isClosed: Boolean get() = ended.isCompleted

    protected fun startReading() {
        socket.launch {
            try {
                for (frame in socket.incoming) {
                    val plain = (frame as? Frame.Binary)?.let { session.open(it.readBytes()) }
                    if (plain == null || !onPlain(plain, frame.data.size)) unopened++
                }
            } finally {
                onEnd()
                ended.complete(Unit)
            }
        }
    }

    /** Takes one opened message; false when it is not what this socket carries. */
    protected abstract suspend fun onPlain(plain: ByteArray, sealedSize: Int): Boolean

    protected abstract fun onEnd()

    /** Seals the next message of this side: the counter moves on whether or not it is sent. */
    fun seal(plain: ByteArray): ByteArray = session.seal(plain)

    suspend fun sendSealed(plain: ByteArray) = sendLock.withLock { socket.send(Frame.Binary(true, session.seal(plain))) }

    /** Sends [frame] as it is: for frames a genuine remote would not send. */
    suspend fun sendRaw(frame: Frame) = sendLock.withLock { socket.send(frame) }

    suspend fun awaitClosed(within: Duration = WAIT) {
        withTimeoutOrNull(within) { ended.await() } ?: throw AssertionError("the socket is still open after $within")
    }

    suspend fun close() = socket.close()
}

/** A `/v3/control` session: [states] and the other [replies], in arrival order. */
class TestLink(socket: DefaultClientWebSocketSession, session: SecureSession) : SealedReader(socket, session) {
    val states = Queue<PlayerState>(Queue.UNLIMITED)
    val replies = Queue<Reply>(Queue.UNLIMITED)

    init {
        startReading()
    }

    override suspend fun onPlain(plain: ByteArray, sealedSize: Int): Boolean {
        when (val reply = Codec.decodeReply(plain)) {
            null -> return false
            is Reply.State -> states.send(reply.state)
            else -> replies.send(reply)
        }
        return true
    }

    override fun onEnd() {
        states.close()
        replies.close()
    }

    suspend fun send(request: Request) = sendSealed(Codec.encode(request))

    suspend fun nextState(): PlayerState = withTimeout(WAIT) { states.receive() }

    /** Reads states until one has [volume]; states in between may have been skipped. */
    suspend fun awaitVolume(volume: Int) {
        while (nextState().volume != volume) continue
    }

    suspend fun nextReply(): Reply = withTimeout(WAIT) { replies.receive() }
}

/** A `/v3/camera` session: each frame opened, and the size it had on the wire. */
class TestCamera(socket: DefaultClientWebSocketSession, session: SecureSession) : SealedReader(socket, session) {
    val frames = Queue<ByteArray>(Queue.UNLIMITED)
    val sealedSizes: MutableList<Int> = java.util.Collections.synchronizedList(mutableListOf())

    init {
        startReading()
    }

    override suspend fun onPlain(plain: ByteArray, sealedSize: Int): Boolean {
        sealedSizes += sealedSize
        frames.send(plain)
        return true
    }

    override fun onEnd() {
        frames.close()
    }

    suspend fun nextFrame(): ByteArray = withTimeout(WAIT) { frames.receive() }
}

suspend fun DefaultClientWebSocketSession.sendBinary(bytes: ByteArray) = send(Frame.Binary(true, bytes))

/** The next frame's bytes, or null once the socket is closed; fails if nothing comes within [within]. */
suspend fun DefaultClientWebSocketSession.nextBinary(within: Duration = WAIT): ByteArray? = withTimeout(within) {
    val frame = incoming.receiveCatching().getOrNull() ?: return@withTimeout null
    (frame as? Frame.Binary)?.readBytes() ?: throw AssertionError("not a binary frame: $frame")
}

/** Fails unless the socket closes within [within] with no frame on it. */
suspend fun DefaultClientWebSocketSession.awaitClosed(within: Duration = WAIT) {
    val frame = withTimeoutOrNull(within) { incoming.receiveCatching() }
        ?: throw AssertionError("the socket is still open after $within")
    if (frame.isSuccess) throw AssertionError("a frame came: ${frame.getOrNull()}")
}

/** Reads whatever comes until the socket closes; fails if it is still open after [within]. */
suspend fun DefaultClientWebSocketSession.drainUntilClosed(within: Duration = WAIT) {
    withTimeoutOrNull(within) { while (incoming.receiveCatching().isSuccess) continue }
        ?: throw AssertionError("the socket is still open after $within")
}

/** True when no frame came within [QUIET] and the socket is still open. */
suspend fun DefaultClientWebSocketSession.staysQuiet(): Boolean =
    withTimeoutOrNull(QUIET) { incoming.receiveCatching() } == null

/**
 * A port for a real server that nothing listens on, on the wildcard address or on 127.0.0.1. The
 * server binds the wildcard address, which the system allows beside another app's server on
 * 127.0.0.1 with the same port; the test's connections to 127.0.0.1 would then reach that app.
 */
fun freePort(): Int {
    repeat(100) {
        val port = ServerSocket(0).use { it.localPort }
        val loopbackFree = try {
            ServerSocket(port, 1, InetAddress.getLoopbackAddress()).close()
            true
        } catch (_: IOException) {
            false
        }
        if (loopbackFree) return port
    }
    error("no port free on both the wildcard address and 127.0.0.1 in 100 tries")
}

/** A remote paired by hand: its entry in [registry], and the [Pairing] it keeps. */
fun RemoteRegistry.pairByHand(name: String = "Test"): Pairing {
    val id = PairingWire.newId()
    val key = SystemCrypto.random(32)
    add(id, name, key)
    return Pairing(playerId, id, key)
}

/**
 * A raw TCP socket with a tiny receive buffer that has done the WebSocket upgrade on [path] and nothing
 * else: it answers nothing, a close frame or a ping included, unless the test makes it.
 */
fun upgradedSocket(port: Int, path: String): Socket {
    val socket = Socket()
    try {
        socket.receiveBufferSize = 1024
        socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
        socket.soTimeout = 2_000
        val output = socket.getOutputStream()
        output.write(
            ("GET $path HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(),
        )
        output.flush()
        // The response head byte by byte, so no frame is consumed.
        val head = StringBuilder()
        val input = socket.getInputStream()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            check(b >= 0) { "closed during the upgrade" }
            head.append(b.toChar())
        }
        check(head.startsWith("HTTP/1.1 101")) { head.toString() }
        return socket
    } catch (e: Throwable) {
        socket.close()
        throw e
    }
}

/** An [upgradedSocket] that also does the session handshake for [pairing], then never reads or answers again. */
fun silentRemote(port: Int, path: String, pairing: Pairing): Socket {
    val socket = upgradedSocket(port, path)
    try {
        val handshake = RemoteHandshake(pairing, channelOf(path))
        writeMaskedBinary(socket.getOutputStream(), handshake.hello())
        val established = handshake.receive(readBinary(socket.getInputStream())) as RemoteHandshake.Result.Established
        writeMaskedBinary(socket.getOutputStream(), established.ready)
        return socket
    } catch (e: Throwable) {
        socket.close()
        throw e
    }
}

/** Reads until the server ends the connection; fails if it is still there after [within]. */
fun Socket.awaitDisconnected(within: Duration = WAIT) {
    val deadline = System.nanoTime() + within.inWholeNanoseconds
    soTimeout = 100
    val input = getInputStream()
    while (true) {
        try {
            if (input.read() < 0) return
        } catch (_: java.net.SocketTimeoutException) {
            if (System.nanoTime() > deadline) throw AssertionError("still connected after $within")
        } catch (_: java.io.IOException) {
            return // reset by the server: gone as well
        }
    }
}

// A client frame: FIN + binary, masked, with a length below 126 (handshake messages are).
private fun writeMaskedBinary(output: OutputStream, payload: ByteArray) {
    check(payload.size < 126)
    val mask = byteArrayOf(1, 2, 3, 4)
    output.write(byteArrayOf(0x82.toByte(), (0x80 or payload.size).toByte()) + mask)
    output.write(ByteArray(payload.size) { (payload[it].toInt() xor mask[it % 4].toInt()).toByte() })
    output.flush()
}

// The next binary server frame (unmasked, short); pings before it are skipped.
private fun readBinary(input: InputStream): ByteArray {
    while (true) {
        val first = input.read()
        val length = input.read() and 0x7F
        check(first >= 0 && length < 126) { "unexpected frame" }
        val payload = input.readNBytes(length)
        if (first and 0x0F == 0x2) return payload
    }
}
