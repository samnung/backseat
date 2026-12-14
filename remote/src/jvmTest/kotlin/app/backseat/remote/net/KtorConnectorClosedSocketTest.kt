package app.backseat.remote.net

import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.SystemCrypto
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A socket the player ends right after the upgrade, so it is already closed (or closing) when the
 * connector makes its pipe: every call fails cleanly, and nothing fails behind its back.
 */
class KtorConnectorClosedSocketTest {

    private val pairing = Pairing("00112233445566aa", "0123456789abcdef", SystemCrypto.random(32))
    private val servers = mutableListOf<TinyWsServer>()
    private val connectors = mutableListOf<KtorConnector>()
    private val uncaught: MutableList<Throwable> = Collections.synchronizedList(mutableListOf())
    private val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

    init {
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
    }

    @AfterTest fun closeAll() {
        connectors.forEach { it.close() }
        servers.forEach { it.close() }
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
    }

    /** A server that upgrades, then closes at once, before the client says anything. */
    private fun closingServer(): TinyWsServer {
        val server = TinyWsServer().also { servers += it }
        thread {
            runCatching {
                server.accept()
                server.closeFrame()
                server.close()
            }
        }
        return server
    }

    private fun connector(server: TinyWsServer) = KtorConnector(CIO.create(), port = server.port).also { connectors += it }

    @Test fun everyCallOnASocketClosedAtOnceFailsCleanly() = runBlocking {
        repeat(ROUNDS) {
            withTimeout(5_000) {
                assertFailsWith<Exception> { connector(closingServer()).open("127.0.0.1", pairing) }
                assertFailsWith<Exception> { connector(closingServer()).camera("127.0.0.1", pairing).toList() }
                assertEquals(PairOutcome.Failed, connector(closingServer()).pair("127.0.0.1", "123456", "Test phone"))
            }
        }
        Thread.sleep(300) // the pipes' goodbyes run in the background
        assertTrue(uncaught.isEmpty(), "uncaught: $uncaught")
    }

    private companion object {
        const val ROUNDS = 20
    }
}
