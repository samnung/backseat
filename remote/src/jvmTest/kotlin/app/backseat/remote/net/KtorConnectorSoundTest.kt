package app.backseat.remote.net

import app.backseat.protocol.SoundFormat
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.SystemCrypto
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `/v3/audio` through the real client engine; the rest is the same code as the camera's. */
class KtorConnectorSoundTest {

    private val pairing = Pairing("00112233445566aa", "0123456789abcdef", SystemCrypto.random(32))
    private val server = TinyWsServer()
    private val connector = KtorConnector(CIO.create(), port = server.port)

    @AfterTest fun closeAll() {
        connector.close()
        server.close()
    }

    @Test fun piecesArriveWholeUpToTheLimit() = runBlocking {
        val piece = ByteArray(SoundFormat.CHUNK_BYTES) { it.toByte() }
        val full = ByteArray(SoundFormat.MAX_CHUNK_BYTES) { it.toByte() }
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Audio)
            server.binary(session.seal(piece))
            server.binary(session.seal(full))
        }
        val got = withTimeout(5_000) { connector.audio("127.0.0.1", pairing).take(2).toList() }
        serving.join()
        assertEquals("GET /v3/audio HTTP/1.1", server.requestLine)
        assertContentEquals(piece, got[0])
        assertContentEquals(full, got[1])
    }

    @Test fun aMessageOverTheLimitEndsTheSocket() = runBlocking {
        val serving = thread {
            server.accept()
            val session = server.handshake(pairing, Channel.Audio)
            runCatching { server.binary(session.seal(ByteArray(SoundFormat.MAX_CHUNK_BYTES + 1))) }
        }
        val got = mutableListOf<Int>()
        val ended = withTimeoutOrNull(3_000) { connector.audio("127.0.0.1", pairing).collect { got += it.size } }
        serving.join()
        assertTrue(ended != null && got.isEmpty(), "ended=$ended got $got")
    }
}
