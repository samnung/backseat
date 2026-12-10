package app.backseat.remote

import app.backseat.protocol.Codec
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.authority
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Test fun pingIsTrueForTheExactAnswer() = answered {
        val c = connector { respond("backseat ok") }
        assertTrue(c.ping("172.20.10.5", 700))
        assertEquals("http://172.20.10.5:8765/ping", requests.single().url.toString())
    }

    @Test fun pingAllowsTrailingWhitespace() = answered {
        assertTrue(connector { respond("backseat ok\r\n") }.ping("172.20.10.5", 700))
    }

    @Test fun pingIsFalseForAnotherProgramOnThePort() = answered {
        assertFalse(connector { respond("backseat-probe ok") }.ping("172.20.10.5", 700))
        assertFalse(connector { respond("") }.ping("172.20.10.5", 700))
        assertFalse(connector { respond("not backseat ok") }.ping("172.20.10.5", 700))
    }

    @Test fun pingIsFalseForOtherStatuses() = answered {
        assertFalse(connector { respond("backseat ok", HttpStatusCode.NotFound) }.ping("172.20.10.5", 700))
        assertFalse(connector { respondError(HttpStatusCode.InternalServerError, "backseat ok") }.ping("172.20.10.5", 700))
    }

    @Test fun pingNeverThrows() = answered {
        assertFalse(connector { throw IllegalStateException("unreachable") }.ping("172.20.10.5", 700))
    }

    @Test fun pingGivesUpAfterTheTimeout() = runTest {
        val c = connector { awaitCancellation() }
        assertFalse(c.ping("172.20.10.5", 700))
        assertEquals(700, currentTime)
    }

    @Test fun libraryIsDecoded() = answered {
        val body = Codec.encode(library(4))
        val c = connector { respond(body) }
        assertEquals(library(4), c.library("172.20.10.5"))
        assertEquals("http://172.20.10.5:8765/library", requests.single().url.toString())
    }

    @Test fun libraryIsNullOnAnyFailure() = answered {
        assertNull(connector { respondError(HttpStatusCode.InternalServerError) }.library("h"))
        assertNull(connector { respond("not json") }.library("h"))
        assertNull(connector { throw IllegalStateException("x") }.library("h"))
    }

    @Test fun libraryIsNullWhenNobodyAnswers() = runTest {
        assertNull(connector { awaitCancellation() }.library("h"))
        assertEquals(5_000, currentTime)
    }

    @Test fun thumbIsTheBodyOr404IsNull() = answered {
        val jpeg = byteArrayOf(1, 2, 3)
        val c = connector { if (it.url.encodedPath == "/thumb/abc") respond(jpeg) else respondError(HttpStatusCode.NotFound) }
        assertContentEquals(jpeg, c.thumb("172.20.10.5", "abc"))
        assertNull(c.thumb("172.20.10.5", "other"))
        assertNull(connector { throw IllegalStateException("x") }.thumb("h", "abc"))
    }

    @Test fun thumbIdIsEncodedInThePath() = answered {
        connector { respond(byteArrayOf(1)) }.thumb("172.20.10.5", "a b/c")
        assertEquals("/thumb/a%20b%2Fc", requests.single().url.encodedPath)
    }

    @Test fun openThrowsWhenTheSocketCannotBeOpened() = answered {
        assertFailsWith<Exception> { connector { respondError(HttpStatusCode.NotFound) }.open("172.20.10.5") }
        assertFailsWith<Exception> { connector { throw IllegalStateException("refused") }.open("172.20.10.5") }
        assertEquals("ws://172.20.10.5:8765/control", requests.first().url.toString())
    }

    @Test fun cameraThrowsWhenTheSocketCannotBeOpened() = answered {
        assertFailsWith<Exception> { connector { respondError(HttpStatusCode.NotFound) }.camera("172.20.10.5").toList() }
        assertFailsWith<Exception> { connector { throw IllegalStateException("refused") }.camera("172.20.10.5").toList() }
        assertEquals("ws://172.20.10.5:8765/camera", requests.first().url.toString())
    }

    @Test fun ipv6LiteralsGoInBrackets() {
        assertEquals("[fe80::1]:8765", authority("fe80::1"))
        assertEquals("[fe80::1]:8765", authority("[fe80::1]"))
        assertEquals("[fe80::1%25en0]:8765", authority("fe80::1%en0"))
        assertEquals("172.20.10.5:8765", authority("172.20.10.5"))
    }

    @Test fun ipv6ZoneReachesTheEngineEncoded() = answered {
        connector { respond("backseat ok") }.ping("fe80::1%en0", 700)
        assertEquals("http://[fe80::1%25en0]:8765/ping", requests.single().url.toString())
    }
}
