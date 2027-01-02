package app.backseat.remote

import app.backseat.protocol.Codec
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PingInfo
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.net.authority
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class KtorConnectorTest {

    /**
     * `runTest` skips virtual time while the engine works on another thread, which would fire every
     * timeout at once; tests that expect an answer run on a real dispatcher. Only the timeout tests
     * use plain `runTest`, where nothing ever answers.
     */
    private fun answered(block: suspend () -> Unit) = runTest { withContext(Dispatchers.Default) { block() } }

    private val requests = mutableListOf<HttpRequestData>()

    private val opened = mutableListOf<KtorConnector>()

    @AfterTest fun closeConnectors() = opened.forEach { it.close() }

    private fun connector(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        KtorConnector(MockEngine { request ->
            requests += request
            handler(request)
        }).also { opened += it }

    private val info = PingInfo(player = PLAYER_ID, pairing = true)

    private fun MockRequestHandleScope.json(info: PingInfo) = respond(Codec.encode(info), headers = headersOf(HttpHeaders.ContentType, "application/json"))

    @Test fun closingReleasesTheEngine() {
        val engine = MockEngine { respond("") }
        KtorConnector(engine).close()
        assertFalse(engine.isActive)
    }

    @Test fun pingGivesThePingInfoOfA200WithTheJson() = answered {
        val c = connector { json(info) }
        assertEquals(info, c.ping("172.20.10.5", 700))
        assertEquals("http://172.20.10.5:8765/v3/ping", requests.single().url.toString())
    }

    @Test fun pingGivesAnotherVersionAsItIs() = answered {
        // The view model tells the parent to update; the ping must not hide it.
        val later = PingInfo(protocol = PROTOCOL_VERSION + 1, player = "a player of the future", pairing = false)
        assertEquals(later, connector { json(later) }.ping("172.20.10.5", 700))
    }

    @Test fun pingIsNullFor404() = answered {
        assertNull(connector { respond(Codec.encode(info), HttpStatusCode.NotFound) }.ping("172.20.10.5", 700))
        assertNull(connector { respondError(HttpStatusCode.InternalServerError, Codec.encode(info)) }.ping("172.20.10.5", 700))
    }

    @Test fun pingIsNullForTheOldBody() = answered {
        assertNull(connector { respond("backseat ok") }.ping("172.20.10.5", 700))
    }

    @Test fun pingIsNullForGarbage() = answered {
        assertNull(connector { respond("") }.ping("172.20.10.5", 700))
        assertNull(connector { respond("{\"protocol\":3}") }.ping("172.20.10.5", 700))
        assertNull(connector { respond("not json") }.ping("172.20.10.5", 700))
        // A version-3 answer must carry a real player id: one could not be paired with.
        assertNull(connector { json(info.copy(player = "not an id")) }.ping("172.20.10.5", 700))
    }

    @Test fun pingNeverThrows() = answered {
        assertNull(connector { throw IllegalStateException("unreachable") }.ping("172.20.10.5", 700))
    }

    @Test fun pingIsNullAfterTheTimeout() = runTest {
        val c = connector { awaitCancellation() }
        assertNull(c.ping("172.20.10.5", 700))
        assertEquals(700, currentTime)
    }

    @Test fun openThrowsWhenTheSocketCannotBeOpened() = answered {
        assertFailsWith<Exception> { connector { respondError(HttpStatusCode.NotFound) }.open("172.20.10.5", pairingWith()) }
        assertFailsWith<Exception> { connector { throw IllegalStateException("refused") }.open("172.20.10.5", pairingWith()) }
        assertEquals("ws://172.20.10.5:8765/v3/control", requests.first().url.toString())
    }

    @Test fun cameraThrowsWhenTheSocketCannotBeOpened() = answered {
        assertFailsWith<Exception> { connector { respondError(HttpStatusCode.NotFound) }.camera("172.20.10.5", pairingWith()).toList() }
        assertFailsWith<Exception> { connector { throw IllegalStateException("refused") }.camera("172.20.10.5", pairingWith()).toList() }
        assertEquals("ws://172.20.10.5:8765/v3/camera", requests.first().url.toString())
    }

    @Test fun pairingIsFailedWhenTheSocketCannotBeOpened() = answered {
        assertEquals(PairOutcome.Failed, connector { respondError(HttpStatusCode.NotFound) }.pair("172.20.10.5", "123456", "Test"))
        assertEquals("ws://172.20.10.5:8765/v3/pair", requests.single().url.toString())
    }

    @Test fun ipv6LiteralsGoInBrackets() {
        assertEquals("[fe80::1]:8765", authority("fe80::1"))
        assertEquals("[fe80::1]:8765", authority("[fe80::1]"))
        assertEquals("[fe80::1%25en0]:8765", authority("fe80::1%en0"))
        assertEquals("172.20.10.5:8765", authority("172.20.10.5"))
    }

    @Test fun ipv6ZoneReachesTheEngineEncoded() = answered {
        connector { json(info) }.ping("fe80::1%en0", 700)
        assertEquals("http://[fe80::1%25en0]:8765/v3/ping", requests.single().url.toString())
    }
}
