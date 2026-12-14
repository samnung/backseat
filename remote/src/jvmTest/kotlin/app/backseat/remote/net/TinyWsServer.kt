package app.backseat.remote.net

import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PlayerHandshake
import app.backseat.protocol.secure.SecureSession
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/**
 * Just enough of a WebSocket server for the connector's tests, playing the player: one client, the
 * upgrade, unmasked frames out, the client's frames in. Blocking; runs on its own thread.
 */
internal class TinyWsServer : AutoCloseable {
    private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).apply { soTimeout = 5_000 }
    val port: Int get() = server.localPort
    @Volatile var requestLine = ""
    private var socket: Socket? = null
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream

    fun accept() {
        val s = server.accept().also { socket = it }
        s.soTimeout = 5_000
        input = DataInputStream(BufferedInputStream(s.getInputStream()))
        output = s.getOutputStream()
        val head = generateSequence { readLine() }.takeWhile { it.isNotEmpty() }.toList()
        requestLine = head.first()
        val key = head.first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
        )
        output.write(
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
                .toByteArray(),
        )
        output.flush()
    }

    private fun readLine(): String {
        val line = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1 || c == '\n'.code) return line.toString()
            if (c != '\r'.code) line.append(c.toChar())
        }
    }

    private fun send(opcode: Int, payload: ByteArray) {
        val head = ByteArrayOutputStream()
        head.write(0x80 or opcode)
        when {
            payload.size < 126 -> head.write(payload.size)
            payload.size <= 0xFFFF -> {
                head.write(126)
                head.write(payload.size shr 8)
                head.write(payload.size and 0xFF)
            }
            else -> {
                head.write(127)
                for (i in 7 downTo 0) head.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt())
            }
        }
        output.write(head.toByteArray())
        output.write(payload)
        output.flush()
    }

    /** How long a read waits before it throws [java.net.SocketTimeoutException]. */
    fun readTimeout(ms: Int) {
        socket!!.soTimeout = ms
    }

    fun binary(bytes: ByteArray) = send(0x2, bytes)
    fun text(s: String) = send(0x1, s.toByteArray())
    fun closeFrame() = send(0x8, byteArrayOf(0x03, 0xE8.toByte())) // 1000, normal

    /** The opcode of the next frame the client sends, or -1 when it dropped the connection. */
    fun nextOpcode(): Int = nextFrame()?.first ?: -1

    /** The next frame the client sends, unmasked, or null when it dropped the connection. */
    fun nextFrame(): Pair<Int, ByteArray>? {
        val b0 = input.read()
        if (b0 == -1) return null
        val b1 = input.read()
        var length = (b1 and 0x7F).toLong()
        if (length == 126L) length = input.readUnsignedShort().toLong() else if (length == 127L) length = input.readLong()
        val mask = if (b1 and 0x80 != 0) ByteArray(4).also { input.readFully(it) } else null
        val payload = ByteArray(length.toInt()).also { input.readFully(it) }
        if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        return (b0 and 0x0F) to payload
    }

    /** The player's side of the handshake for [pairing] on [channel]: Hello in, Welcome out, Ready in. */
    fun handshake(pairing: Pairing, channel: Channel): SecureSession {
        val handshake = PlayerHandshake(channel, keyOf = { if (it == pairing.remoteId) pairing.key else null })
        val answer = handshake.receiveHello(nextFrame()!!.second) as PlayerHandshake.Answer.Welcome
        binary(answer.message)
        return checkNotNull(handshake.receiveReady(nextFrame()!!.second)) { "Ready did not open" }
    }

    /** Answers a Hello on [channel] with NotPaired, as a player that does not know the remote. */
    fun refuse(channel: Channel) {
        val handshake = PlayerHandshake(channel, keyOf = { null })
        val answer = handshake.receiveHello(nextFrame()!!.second) as PlayerHandshake.Answer.NotPaired
        binary(answer.message)
    }

    override fun close() {
        runCatching { socket?.close() }
        server.close()
    }
}
