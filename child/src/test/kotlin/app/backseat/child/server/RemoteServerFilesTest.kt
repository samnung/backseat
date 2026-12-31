package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.library.OpenVideo
import app.backseat.child.library.VideoFiles
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.FileEntry
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.SystemCrypto
import app.backseat.remote.net.FileLinkException
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.NotPairedException
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** `/v3/files` on a real port, asked by the remote's own connector. */
class RemoteServerFilesTest {

    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private class Files(val videos: MutableMap<String, ByteArray>) : VideoFiles {
        val open = AtomicInteger()
        val opened = AtomicInteger()
        @Volatile var failsFrom = Long.MAX_VALUE

        override suspend fun entries() = videos.map { (id, bytes) -> FileEntry(id, "mark-$id", "Cars", "$id.mp4", bytes.size.toLong()) }

        override suspend fun open(id: String): OpenVideo? = videos[id]?.let { bytes ->
            open.incrementAndGet()
            opened.incrementAndGet()
            object : OpenVideo {
                override fun read(from: Long, max: Int): ByteArray {
                    if (from >= failsFrom) throw IOException("gone")
                    if (from >= bytes.size) return ByteArray(0)
                    return bytes.copyOfRange(from.toInt(), minOf(bytes.size.toLong(), from + max).toInt())
                }

                override fun close() {
                    open.decrementAndGet()
                }
            }
        }
    }

    private fun film(size: Int) = ByteArray(size) { (it * 13 + it / 256).toByte() }

    private val exact = film(FILE_PIECE_BYTES * 2)
    private val files = Files(mutableMapOf("long" to film(FILE_PIECE_BYTES * 9 + 77), "exact" to exact, "empty" to ByteArray(0)))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = FakeStore().apply { pin = "1234" }
    private val registry = RemoteRegistry(store)
    private val camera = FakeCamera()
    private val controller = CarController(FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), store, FakeSource(), camera, scope)
    private val pairing: Pairing = registry.pairByHand()
    private val port = freePort()
    private val server = RemoteServer(
        controller, camera, controller.cameraWatchers, thumb = { null }, registry,
        PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 }), files = files,
    ).also { it.start(port) }
    private val connector = KtorConnector(CIO.create(), port)

    @After fun tearDown() {
        connector.close()
        server.stop()
        scope.cancel()
    }

    private suspend fun link() = connector.files(HOST, pairing)
    private fun List<ByteArray>.joined() = fold(ByteArray(0)) { all, piece -> all + piece }

    @Test fun listsAndHandsOutWholeVideos() = runBlocking<Unit> {
        val link = link()
        assertEquals(files.entries(), link.list())
        for ((id, bytes) in files.videos) {
            assertArrayEquals(id, bytes, link.pieces(id, 0).toList().joined())
            assertEquals(SystemCrypto.sha256(bytes).toHexString(), link.sum(id))
        }
        assertEquals("each file is opened once", 3, files.opened.get())
        link.close()
        while (files.open.get() > 0) delay(10)
    }

    @Test fun goesOnFromAnyByte() = runBlocking<Unit> {
        val link = link()
        val bytes = files.videos.getValue("long")
        for (from in listOf(1, FILE_PIECE_BYTES + 3, bytes.size - 1, bytes.size)) {
            assertArrayEquals("$from", bytes.copyOfRange(from, bytes.size), link.pieces("long", from.toLong()).toList().joined())
        }
        assertArrayEquals(ByteArray(0), link.pieces("exact", exact.size.toLong()).toList().joined())
        link.close()
    }

    @Test fun aVideoThatIsNotThereOrGoesAwayFails() = runBlocking<Unit> {
        assertThrows(FileLinkException::class.java) { runBlocking { link().pieces("other", 0).toList() } }
        assertThrows(FileLinkException::class.java) { runBlocking { link().sum("other") } }
        files.failsFrom = FILE_PIECE_BYTES * 3L
        assertThrows(FileLinkException::class.java) { runBlocking { link().pieces("long", 0).toList() } }
        files.failsFrom = Long.MAX_VALUE
        val link = link()
        assertArrayEquals(exact, link.pieces("exact", 0).toList().joined()) // the server is none the worse
        link.close()
    }

    @Test fun aRemoteThatLeavesHalfwayLeavesNoFileOpen() = runBlocking<Unit> {
        val link = link()
        assertTrue(link.pieces("long", 0).first().isNotEmpty())
        link.close()
        while (files.opened.get() == 0 || files.open.get() > 0) delay(10)
    }

    @Test fun onlyPairedRemotesAreServed() = runBlocking<Unit> {
        val stranger = Pairing(pairing.playerId, PairingWire.newId(), SystemCrypto.random(32))
        assertThrows(NotPairedException::class.java) { runBlocking { connector.files(HOST, stranger) } }
        assertEquals(0, files.opened.get())
    }

    @Test fun aRemovedRemoteIsCutOff() = runBlocking<Unit> {
        val link = link()
        link.list()
        registry.remove(pairing.remoteId)
        assertThrows(FileLinkException::class.java) { runBlocking { repeat(100) { link.list(); delay(20) } } }
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}
