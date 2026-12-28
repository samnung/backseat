package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.library.InboxTurn
import app.backseat.child.nas.FakeMovies
import app.backseat.child.nas.FakeNas
import app.backseat.child.nas.FakeNasStore
import app.backseat.child.nas.NasDesk
import app.backseat.child.nas.NasFetcher
import app.backseat.child.nas.film
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.NasPlace
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasReply
import app.backseat.protocol.NasRequest
import app.backseat.protocol.NasWait
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.NasLinkException
import app.backseat.remote.net.NotPairedException
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** `/v3/nas` on a real port, asked by the remote's own connector. */
class RemoteServerNasTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private val nas = FakeNas().apply { files["TV/Krtek/1.mp4"] = film(1000); files["TV/Krtek/2.mp4"] = film(2000, 5) }
    private val nasStore = FakeNasStore()
    private val movies = FakeMovies()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fetcher = NasFetcher(nas, nasStore, movies, movies, InboxTurn(), MutableStateFlow<NasWait?>(null), emptyFlow(), Dispatchers.IO)
        .also { scope.launch { it.run() } }
    private val store = FakeStore().apply { pin = "1234" }
    private val registry = RemoteRegistry(store)
    private val camera = FakeCamera()
    private val controller = CarController(FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), store, FakeSource(), camera, scope)
    private val pairing = registry.pairByHand()
    private fun server(desk: NasDesk?, port: Int) = RemoteServer(
        controller, camera, controller.cameraWatchers, thumb = { null }, registry,
        PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 }), nas = desk,
    ).also { it.start(port) }
    private val port = freePort()
    private val server = server(NasDesk(fetcher) { listOf(NasPlace("Home", "10.0.0.2")) }, port)
    private val connector = KtorConnector(CIO.create(), port)

    @After fun tearDown() {
        connector.close()
        server.stop()
        scope.cancel()
    }

    @Test fun fromSigningInToVideosOnThePlayer() = runBlocking<Unit> {
        val link = connector.nas(HOST, pairing)
        assertEquals(NasReply.Places(listOf(NasPlace("Home", "10.0.0.2"))), link.ask(NasRequest.Find))
        assertEquals(NasReply.Failed(NasProblem.Refused), link.ask(NasRequest.Folders("")))
        assertEquals(NasReply.Failed(NasProblem.Refused), link.ask(NasRequest.SignIn("10.0.0.2", "video", "me", "wrong")))
        assertEquals(null, nasStore.memory)
        val signedIn = link.ask(NasRequest.SignIn(" smb://10.0.0.2/ ", "/video/", "me", "right"))
        assertEquals("10.0.0.2" to "video", (signedIn as NasReply.Now).status.let { it.address to it.share })
        assertFalse("the password stays on the player", "right" in signedIn.toString())
        assertEquals(NasReply.Inside(listOf("TV")), link.ask(NasRequest.Folders("")))
        assertEquals(NasReply.Failed(NasProblem.NoFolder), link.ask(NasRequest.Folders("../..")))
        link.ask(NasRequest.Use("TV"))
        link.ask(NasRequest.Want("Krtek", true))
        link.close() // the parent leaves; the player goes on by itself (after its ten seconds)
        while (movies.videos.size < 2) delay(100)
        val again = connector.nas(HOST, pairing)
        var show = (again.ask(NasRequest.Status) as NasReply.Now).status.shows.single()
        while (show.have < 2) { delay(100); show = (again.ask(NasRequest.Status) as NasReply.Now).status.shows.single() }
        assertTrue(show.wanted)
        again.close()
    }

    @Test fun onlyPairedRemotesAreAnswered() {
        val stranger = Pairing(pairing.playerId, "0123456789abcdef0123456789abcdef".take(pairing.remoteId.length), pairing.key)
        assertThrows(NotPairedException::class.java) { runBlocking { connector.nas(HOST, stranger) } }
    }

    @Test fun aPlayerWithoutItHangsUp() {
        val port = freePort()
        val plain = server(null, port)
        val to = KtorConnector(CIO.create(), port)
        try {
            assertThrows(NasLinkException::class.java) { runBlocking { to.nas(HOST, pairing).ask(NasRequest.Status) } }
        } finally {
            to.close()
            plain.stop()
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}
