package app.backseat.remote.net

import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PlayerPairing
import app.backseat.remote.FakeConnector
import app.backseat.remote.FakeHostStore
import app.backseat.remote.PairingHint
import app.backseat.remote.RemoteViewModel
import app.backseat.remote.pairingStore
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A pairing the player has kept is kept by the remote too, even when the view model is stopped (iOS
 * resigning active) while the connector waits for the player to close the pairing socket. The view
 * model, with the real connector's pairing against a tiny server playing the player, which keeps the
 * remote and then never closes.
 */
class PairingKeptOnStopTest {

    private val server = TinyWsServer()
    private val connector = KtorConnector(CIO.create(), port = server.port)
    private val ui = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + ui)

    @AfterTest fun closeAll() {
        scope.cancel()
        ui.close()
        connector.close()
        server.close()
    }

    /** Pings answered by the fake (pairing mode open), the exchange by the real connector against [server]. */
    private inner class Wifi(private val fake: FakeConnector) : Connector by fake {
        override suspend fun pair(host: String, code: String, name: String, keep: (Pairing) -> Unit): PairOutcome =
            connector.pair("127.0.0.1", code, name, keep)
    }

    @Test fun aPairingIsKeptWhenStoppedWhileWaitingForThePlayersClose() = runBlocking {
        val fake = FakeConnector().apply {
            answering = setOf(HOST)
            pairingOpen = true
        }
        val pairings = pairingStore()
        val vm = RemoteViewModel(Wifi(fake), Discovery(fake, hosts = listOf(HOST)), FakeHostStore(), pairings, "Test phone", scope)
        val kept = CountDownLatch(1)
        var keptRemote: String? = null
        val serving = thread {
            server.accept()
            val exchange = PlayerPairing(CODE, PLAYER, REMOTE)
            while (true) {
                val (_, message) = server.nextFrame() ?: return@thread
                when (val step = exchange.receive(message)) {
                    is PlayerPairing.Step.Send -> step.messages.forEach { server.binary(it) }
                    is PlayerPairing.Step.Paired -> {
                        keptRemote = step.remoteId // the player keeps the remote, and does not close yet
                        kept.countDown()
                        return@thread
                    }
                    is PlayerPairing.Step.Failed -> return@thread
                }
            }
        }
        withContext(ui) { vm.start() }
        withTimeout(WAIT_MS) { vm.ui.first { it.pairing == PairingHint.EnterCode } }
        withContext(ui) { vm.submitCode(CODE) }
        assertTrue(kept.await(WAIT_MS, TimeUnit.MILLISECONDS), "the exchange did not finish")
        serving.join()
        withContext(ui) { vm.stop() } // the remote is in its wait for the player's close
        val made: Pairing = assertNotNull(withContext(ui) { pairings.pairing }, "the pairing was lost with the cancelled wait")
        assertEquals(keptRemote, made.remoteId)
        assertEquals(PLAYER, made.playerId)
    }

    private companion object {
        const val HOST = "172.20.10.5"
        const val CODE = "123456"
        const val PLAYER = app.backseat.remote.PLAYER_ID
        const val REMOTE = "0123456789abcdef"
        const val WAIT_MS = 5_000L
    }
}
