package app.backseat.remote.net

import app.backseat.protocol.secure.PlayerPairing
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `/v3/pair` through the real client engine, against a tiny server playing the player's side of the exchange. */
class KtorConnectorPairTest {

    private val servers = mutableListOf<TinyWsServer>()
    private val connectors = mutableListOf<KtorConnector>()

    @AfterTest fun closeAll() {
        connectors.forEach { it.close() }
        servers.forEach { it.close() }
    }

    private fun server() = TinyWsServer().also { servers += it }
    private fun connector(server: TinyWsServer) = KtorConnector(CIO.create(), port = server.port).also { connectors += it }

    /** The player's end of one exchange with [code], up to the remote's last message; true when it paired. */
    private fun TinyWsServer.servePairing(code: String): Boolean {
        val exchange = PlayerPairing(code, PLAYER, REMOTE)
        while (true) {
            val (opcode, message) = nextFrame() ?: return false
            check(opcode == 0x2) { "opcode $opcode" }
            when (val step = exchange.receive(message)) {
                is PlayerPairing.Step.Send -> step.messages.forEach { binary(it) }
                is PlayerPairing.Step.Paired -> return true
                is PlayerPairing.Step.Failed -> {
                    step.messages.forEach { binary(it) }
                    return false
                }
            }
        }
    }

    @Test fun afterPairingTheRemoteWaitsForThePlayerToClose() = runBlocking {
        val server = server()
        var paired = false
        var hungUpEarly = true
        var answer = -2
        val serving = thread {
            server.accept()
            paired = server.servePairing(CODE)
            // The player stores the remote now: the remote must not hang up meanwhile.
            server.readTimeout(300)
            hungUpEarly = runCatching { server.nextFrame() }.exceptionOrNull() !is SocketTimeoutException
            server.readTimeout(5_000)
            server.closeFrame()
            answer = server.nextOpcode()
        }
        val outcome = withTimeout(5_000) { connector(server).pair("127.0.0.1", CODE, "Test phone") }
        serving.join()
        assertEquals("GET /v3/pair HTTP/1.1", server.requestLine)
        assertTrue(paired)
        val pairing = assertIs<PairOutcome.Paired>(outcome).pairing
        assertEquals(PLAYER, pairing.playerId)
        assertEquals(REMOTE, pairing.remoteId)
        assertTrue(!hungUpEarly, "the remote closed before the player did")
        // Then the connection ends: with an answering close frame, or (Ktor's client does either) dropped.
        assertTrue(answer == 0x8 || answer == -1, "after the player's close: $answer")
    }

    @Test fun thePairingIsKeptOnceAndOnlyAfterThePlayerClosed() = runBlocking {
        val server = server()
        val keeps = AtomicInteger()
        var keptBeforeTheClose = -1
        val serving = thread {
            server.accept()
            check(server.servePairing(CODE))
            // The player is storing the remote: the remote must not act on the pairing yet.
            server.readTimeout(300)
            runCatching { server.nextFrame() }
            keptBeforeTheClose = keeps.get()
            server.readTimeout(5_000)
            server.closeFrame()
            server.nextOpcode()
        }
        val outcome = withTimeout(5_000) { connector(server).pair("127.0.0.1", CODE, "Test phone") { keeps.incrementAndGet() } }
        serving.join()
        assertIs<PairOutcome.Paired>(outcome)
        assertEquals(0, keptBeforeTheClose)
        assertEquals(1, keeps.get())
    }

    @Test fun aPairingCancelledBeforeTheExchangeMadeOneKeepsNothing() = runBlocking {
        val server = server()
        val keeps = AtomicInteger()
        val keyRead = CountDownLatch(1)
        val serving = thread {
            server.accept()
            server.nextFrame() // the RemoteKey; the player then says nothing
            keyRead.countDown()
            server.readTimeout(5_000)
            runCatching { server.nextFrame() }
        }
        val connector = connector(server)
        val pairing = launch(Dispatchers.Default) { connector.pair("127.0.0.1", CODE, "Test phone") { keeps.incrementAndGet() } }
        assertTrue(keyRead.await(5, TimeUnit.SECONDS))
        pairing.cancelAndJoin()
        serving.join()
        assertEquals(0, keeps.get())
    }

    @Test fun aPlayerThatNeverClosesIsLeftAfterTwoSeconds() = runBlocking {
        val server = server()
        var closedAfterMs = -1L
        var opcode = -2
        val serving = thread {
            server.accept()
            check(server.servePairing(CODE))
            val paired = System.nanoTime()
            opcode = server.nextOpcode()
            closedAfterMs = (System.nanoTime() - paired) / 1_000_000
        }
        val outcome = withTimeout(5_000) { connector(server).pair("127.0.0.1", CODE, "Test phone") }
        serving.join()
        assertIs<PairOutcome.Paired>(outcome)
        // The remote ends the connection after its wait: with a close frame, or (Ktor's client does either) dropped.
        assertTrue(opcode == 0x8 || opcode == -1, "the first frame after the exchange: $opcode")
        assertTrue(closedAfterMs in 1_800..3_500, "closed after $closedAfterMs ms")
    }

    @Test fun aWrongCodeIsWrongCodeAndThePlayerHearsWhy() = runBlocking {
        val server = server()
        var paired = true
        val serving = thread {
            server.accept()
            paired = server.servePairing("654321")
        }
        val outcome = withTimeout(5_000) { connector(server).pair("127.0.0.1", CODE, "Test phone") }
        serving.join()
        assertEquals(PairOutcome.WrongCode, outcome)
        assertTrue(!paired)
    }

    private companion object {
        const val CODE = "123456"
        const val PLAYER = "00112233445566aa"
        const val REMOTE = "0123456789abcdef"
    }
}
