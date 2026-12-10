package app.backseat.remote.net

import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `/camera` through the real client engine, against just enough of a WebSocket server. */
class KtorConnectorCameraTest {

    /** One client: the handshake, unmasked frames out, the client's frames in. Blocking; runs on its own thread. */
    private class TinyWsServer : AutoCloseable {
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

        fun binary(bytes: ByteArray) = send(0x2, bytes)
        fun text(s: String) = send(0x1, s.toByteArray())
        fun closeFrame() = send(0x8, byteArrayOf(0x03, 0xE8.toByte())) // 1000, normal

        /** The opcode of the next frame the client sends, or -1 when it dropped the connection. */
        fun nextOpcode(): Int {
            val b0 = input.read()
            if (b0 == -1) return -1
            val b1 = input.read()
            var length = (b1 and 0x7F).toLong()
            if (length == 126L) length = input.readUnsignedShort().toLong() else if (length == 127L) length = input.readLong()
            if (b1 and 0x80 != 0) input.readFully(ByteArray(4))
            input.readFully(ByteArray(length.toInt()))
            return b0 and 0x0F
        }

        override fun close() {
            runCatching { socket?.close() }
            server.close()
        }
    }

    private val servers = mutableListOf<TinyWsServer>()
    private val connectors = mutableListOf<KtorConnector>()

    @AfterTest fun closeAll() {
        connectors.forEach { it.close() }
        servers.forEach { it.close() }
    }

    private fun server() = TinyWsServer().also { servers += it }
    private fun connector(server: TinyWsServer) = KtorConnector(CIO.create(), port = server.port).also { connectors += it }

    @Test fun binaryMessagesArriveWholeUpTo64KbAndTextIsIgnored() = runBlocking {
        val server = server()
        val small = byteArrayOf(1, 2, 3)
        val full = ByteArray(CAMERA_MAX_FRAME_BYTES) { it.toByte() }
        val serving = thread {
            server.accept()
            server.text("not a picture")
            server.binary(small)
            server.binary(full)
        }
        val got = withTimeout(5_000) { connector(server).camera("127.0.0.1").take(2).toList() }
        serving.join()
        assertEquals("GET /camera HTTP/1.1", server.requestLine)
        assertContentEquals(small, got[0])
        assertContentEquals(full, got[1])
    }

    @Test fun aMessageOver64KbEndsTheSocketWithoutBeingKept() = runBlocking {
        val server = server()
        val serving = thread {
            server.accept()
            server.binary(ByteArray(CAMERA_MAX_FRAME_BYTES + 1))
            runCatching { server.binary(byteArrayOf(7)) } // the client may already be gone
        }
        val got = mutableListOf<Int>()
        val ended = kotlinx.coroutines.withTimeoutOrNull(3_000) { connector(server).camera("127.0.0.1").collect { got += it.size } }
        serving.join()
        assertTrue(ended != null && got.isEmpty(), "ended=$ended got $got")
    }

    @Test fun theAndroidClosingTheSocketEndsTheFlow() = runBlocking {
        val server = server()
        val serving = thread {
            server.accept()
            server.binary(byteArrayOf(5))
            server.closeFrame()
        }
        val got = withTimeout(5_000) { connector(server).camera("127.0.0.1").toList() }
        serving.join()
        assertEquals(listOf(5), got.map { it.single().toInt() })
    }

    @Test fun cancellingTheCollectorClosesTheSocket() = runBlocking {
        val server = server()
        var answer = 0
        val serving = thread {
            server.accept()
            server.binary(byteArrayOf(5))
            answer = server.nextOpcode()
        }
        val first = withTimeout(5_000) { connector(server).camera("127.0.0.1").first() }
        serving.join()
        assertEquals(5, first.single().toInt())
        assertEquals(0x8, answer, "the client sends a close frame")
    }
}
