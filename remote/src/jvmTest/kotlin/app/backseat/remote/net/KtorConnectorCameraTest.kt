package app.backseat.remote.net

import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.SEAL_TAG_BYTES
import app.backseat.protocol.secure.SystemCrypto
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** `/v3/camera` through the real client engine, against just enough of a WebSocket server playing the player. */
class KtorConnectorCameraTest {

    private val pairing = Pairing("00112233445566aa", "0123456789abcdef", SystemCrypto.random(32))

    private val servers = mutableListOf<TinyWsServer>()
    private val connectors = mutableListOf<KtorConnector>()

    @AfterTest fun closeAll() {
        connectors.forEach { it.close() }
        servers.forEach { it.close() }
    }

    private fun server() = TinyWsServer().also { servers += it }
    private fun connector(server: TinyWsServer) = KtorConnector(CIO.create(), port = server.port).also { connectors += it }

    @Test fun sealedFramesArriveWholeUpToTheLimit() = runBlocking {
        val server = server()
        val small = byteArrayOf(1, 2, 3)
        val full = ByteArray(CAMERA_MAX_FRAME_BYTES) { it.toByte() }
        var sealedSize = 0
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Camera)
            server.binary(session.seal(small))
            val sealedFull = session.seal(full)
            sealedSize = sealedFull.size
            server.binary(sealedFull)
        }
        val got = withTimeout(5_000) { connector(server).camera("127.0.0.1", pairing).take(2).toList() }
        serving.join()
        assertEquals("GET /v3/camera HTTP/1.1", server.requestLine)
        assertEquals(CAMERA_MAX_FRAME_BYTES + SEAL_TAG_BYTES, sealedSize)
        assertContentEquals(small, got[0])
        assertContentEquals(full, got[1])
    }

    @Test fun aMessageOverTheLimitEndsTheSocketWithoutBeingKept() = runBlocking {
        val server = server()
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Camera)
            server.binary(session.seal(ByteArray(CAMERA_MAX_FRAME_BYTES + 1)))
            runCatching { server.binary(session.seal(byteArrayOf(7))) } // the client may already be gone
        }
        val got = mutableListOf<Int>()
        val ended = kotlinx.coroutines.withTimeoutOrNull(3_000) { connector(server).camera("127.0.0.1", pairing).collect { got += it.size } }
        serving.join()
        assertTrue(ended != null && got.isEmpty(), "ended=$ended got $got")
    }

    @Test fun aFrameThatDoesNotOpenEndsTheSocket() = runBlocking {
        val server = server()
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Camera)
            server.binary(session.seal(byteArrayOf(5)))
            server.binary(ByteArray(40) { 9 }) // sealed by no key of this session
            runCatching { server.binary(session.seal(byteArrayOf(6))) }
        }
        val got = withTimeout(5_000) { connector(server).camera("127.0.0.1", pairing).toList() }
        serving.join()
        assertEquals(listOf(5), got.map { it.single().toInt() })
    }

    @Test fun aTextFrameEndsTheSocket() = runBlocking {
        val server = server()
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Camera)
            server.text("not a picture")
            runCatching { server.binary(session.seal(byteArrayOf(6))) }
        }
        val got = withTimeout(5_000) { connector(server).camera("127.0.0.1", pairing).toList() }
        serving.join()
        assertTrue(got.isEmpty())
    }

    @Test fun aPlayerThatDoesNotKnowTheRemoteGivesNotPaired() = runBlocking {
        val server = server()
        val serving = thread {
            server.accept()
            server.refuse(Channel.Camera)
        }
        withTimeout(5_000) {
            assertFailsWith<NotPairedException> { connector(server).camera("127.0.0.1", pairing).toList() }
        }
        serving.join()
    }

    @Test fun theAndroidClosingTheSocketEndsTheFlow() = runBlocking {
        val server = server()
        val arrived = CountDownLatch(1)
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Camera)
            server.binary(session.seal(byteArrayOf(5)))
            // Closing right behind a frame may lose it (Ktor ends the session under it); here it has arrived.
            arrived.await(5, TimeUnit.SECONDS)
            server.closeFrame()
        }
        val got = mutableListOf<ByteArray>()
        withTimeout(5_000) {
            connector(server).camera("127.0.0.1", pairing).collect {
                got += it
                arrived.countDown()
            }
        }
        serving.join()
        assertEquals(listOf(5), got.map { it.single().toInt() })
    }

    @Test fun afterReadyTheRemoteSendsNothingAndCancellingClosesTheSocket() = runBlocking {
        val server = server()
        var answer = -2
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Camera)
            server.binary(session.seal(byteArrayOf(5)))
            answer = server.nextOpcode() // the first frame after Ready; a socket left open throws, and leaves -2
        }
        val first = withTimeout(5_000) { connector(server).camera("127.0.0.1", pairing).first() }
        serving.join()
        assertEquals(5, first.single().toInt())
        // Nothing but the end of the connection: with a close frame, or (Ktor's client does either) dropped.
        assertTrue(answer == 0x8 || answer == -1, "the first frame after Ready: $answer")
    }
}
