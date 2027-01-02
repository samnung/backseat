package app.backseat.child.server

import app.backseat.child.core.CarController
import app.backseat.child.core.FakeCamera
import app.backseat.child.core.FakeDevice
import app.backseat.child.core.FakeEngine
import app.backseat.child.core.FakeSource
import app.backseat.child.core.FakeStore
import app.backseat.child.library.IncomingVideo
import app.backseat.child.library.OpenVideo
import app.backseat.child.library.VideoFiles
import app.backseat.child.library.VideoInbox
import app.backseat.child.pairing.PairingDesk
import app.backseat.child.pairing.RemoteRegistry
import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.FILE_PUT_BYTES
import app.backseat.protocol.FileEntry
import app.backseat.protocol.KEEP_FREE_BYTES
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.SystemCrypto
import app.backseat.remote.net.FileLink
import app.backseat.remote.net.FileLinkException
import app.backseat.remote.net.KtorConnector
import app.backseat.remote.net.NotPairedException
import app.backseat.remote.net.Sent
import io.ktor.client.engine.cio.CIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** `/v3/files` on a real port, asked by the remote's own connector. */
class RemoteServerFilesTest {

    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    private class Files(videos: Map<String, ByteArray>) : VideoFiles {
        val videos = ConcurrentHashMap(videos)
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

    /** Half-finished and finished videos in memory, by mark. */
    private class Inbox(private val into: Files) : VideoInbox {
        val halves = ConcurrentHashMap<String, ByteArray>()
        val names = ConcurrentHashMap<String, String>()
        val open = AtomicInteger()
        @Volatile var free = 100_000_000_000L
        @Volatile var failsFrom = Long.MAX_VALUE

        override fun freeBytes() = free

        override suspend fun open(mark: String, folder: String, name: String): IncomingVideo? {
            if (!name.endsWith(".mp4")) return null
            check(open.incrementAndGet() == 1) { "two at once" }
            return object : IncomingVideo {
                override var have = halves[mark]?.size?.toLong() ?: 0
                override fun add(bytes: ByteArray) {
                    if (have >= failsFrom) throw IOException("full")
                    halves[mark] = (halves[mark] ?: ByteArray(0)) + bytes
                    have += bytes.size
                }
                override fun read(from: Long, max: Int) = halves[mark]!!.let { if (from >= it.size) ByteArray(0) else it.copyOfRange(from.toInt(), minOf(it.size.toLong(), from + max).toInt()) }
                override fun keep() {
                    into.videos[mark] = halves.remove(mark)!!
                    names[mark] = "$folder|$name"
                }
                override fun discard() { halves.remove(mark) }
                override fun close() { open.decrementAndGet() }
            }
        }
    }

    private fun film(size: Int) = ByteArray(size) { (it * 13 + it / 256).toByte() }

    private val exact = film(FILE_PIECE_BYTES * 2)
    private val files = Files(mapOf("long" to film(FILE_PIECE_BYTES * 9 + 77), "exact" to exact, "empty" to ByteArray(0)))
    private val inbox = Inbox(files)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = FakeStore().apply { pin = "1234" }
    private val registry = RemoteRegistry(store)
    private val camera = FakeCamera()
    private val controller = CarController(FakeEngine(), FakeDevice(volume = 5, volumeMax = 15), store, FakeSource(), camera, scope)
    private val pairing: Pairing = registry.pairByHand()
    private val port = freePort()
    private val logged = CopyOnWriteArrayList<String>()
    private val server = RemoteServer(
        controller, camera, controller.cameraWatchers, thumb = { null }, registry,
        PairingDesk(registry, scope, clock = { System.nanoTime() / 1_000_000 }), log = { logged += it }, files = files, inbox = inbox,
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

    // --- To the player ---

    private val own = film(FILE_PUT_BYTES * 40 + 9)
    private val ownMark = "ab".repeat(32)
    private fun entry(bytes: ByteArray = own, mark: String = ownMark, folder: String = "Trips", name: String = "own.mp4") =
        FileEntry("", mark, folder, name, bytes.size.toLong())

    private suspend fun FileLink.give(bytes: ByteArray = own, video: FileEntry = entry(bytes), sum: ByteArray = bytes, onSent: (Long) -> Unit = {}) =
        send(video, { SystemCrypto.sha256(sum).toHexString() }, { from, max -> bytes.copyOfRange(from.toInt(), minOf(bytes.size.toLong(), from + max).toInt()) }, onSent)

    @Test fun aVideoSentArrivesWhole() = runBlocking<Unit> {
        val link = link()
        val heard = mutableListOf<Long>()
        assertEquals(Sent.Kept, link.give { heard += it })
        assertArrayEquals(own, files.videos[ownMark])
        assertEquals("Trips|own.mp4", inbox.names[ownMark])
        assertEquals(0L, heard.first())
        assertEquals(own.size.toLong(), heard.last())
        assertEquals(heard.sorted(), heard)
        assertTrue(link.list().any { it.id == ownMark }) // the same socket goes on
        link.close()
    }

    @Test fun sendingGoesOnAfterABreak() = runBlocking<Unit> {
        val link = link()
        runCatching { link.give { if (it >= own.size / 2) throw IllegalStateException("the app was left") } }
        link.close()
        while (inbox.open.get() > 0) delay(10)
        val had = inbox.halves[ownMark]!!.size
        assertTrue("$had", had >= own.size / 2)
        val again = link()
        val heard = mutableListOf<Long>()
        assertEquals(Sent.Kept, again.give { heard += it })
        assertEquals(had.toLong(), heard.first())
        assertArrayEquals(own, files.videos[ownMark])
        again.close()
    }

    @Test fun oneThatDoesNotAgreeIsThrownAway() = runBlocking<Unit> {
        val link = link()
        assertEquals(Sent.Wrong, link.give(sum = exact))
        assertEquals(0, inbox.halves.size)
        assertEquals(null, files.videos[ownMark])
        inbox.halves[ownMark] = film(own.size + 5) // more than all of it from an earlier try
        assertEquals(Sent.Kept, link.give())
        assertArrayEquals(own, files.videos[ownMark])
        link.close()
    }

    @Test fun noRoomNoVideoNameAndNoPathOutOfTheFolder() = runBlocking<Unit> {
        val link = link()
        inbox.free = KEEP_FREE_BYTES + own.size - 7
        assertEquals(Sent.Full(7), link.give())
        inbox.free = Long.MAX_VALUE / 2
        for (bad in listOf(entry(name = "own.txt"), entry(name = "../own.mp4"), entry(folder = "../.."), entry(folder = "/sdcard"), entry(mark = "../x"), entry(bytes = ByteArray(0)))) {
            assertEquals("$bad", Sent.Refused, link.give(video = bad))
        }
        assertEquals(0, inbox.halves.size)
        assertEquals(0, inbox.open.get())
        assertEquals(Sent.Kept, link.give())
        link.close()
    }

    @Test fun moreThanAnnouncedEndsIt() = runBlocking<Unit> {
        val link = link()
        val lie = entry().copy(bytes = FILE_PUT_BYTES.toLong())
        assertThrows(FileLinkException::class.java) {
            runBlocking { link.send(lie, { "" }, { _, _ -> ByteArray(FILE_PUT_BYTES + 1) }, {}) }
        }
        link.close()
        while (inbox.open.get() > 0) delay(10)
        assertEquals(null, files.videos[ownMark])
    }

    @Test fun aStorageErrorEndsItAndTheNextTryGoesOn() = runBlocking<Unit> {
        inbox.failsFrom = FILE_PUT_BYTES * 5L
        val link = link()
        assertThrows(FileLinkException::class.java) { runBlocking { link.give() } }
        link.close()
        assertEquals(listOf("files: Put ended on java.io.IOException"), logged)
        inbox.failsFrom = Long.MAX_VALUE
        val again = link()
        assertEquals(Sent.Kept, again.give())
        assertArrayEquals(own, files.videos[ownMark])
        again.close()
    }

    @Test fun oneRemoteAtATimeSends() = runBlocking<Unit> {
        val first = link()
        val second = link()
        val begun = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val sending = async(Dispatchers.Default) {
            first.send(entry(), { SystemCrypto.sha256(own).toHexString() }, { from, max ->
                begun.complete(Unit)
                go.await()
                own.copyOfRange(from.toInt(), minOf(own.size.toLong(), from + max).toInt())
            }, {})
        }
        begun.await()
        val other = entry(exact, mark = "cd".repeat(32), name = "other.mp4")
        val waiting = async(Dispatchers.Default) { second.give(exact, other) }
        delay(200)
        assertTrue(waiting.isActive)
        go.complete(Unit)
        assertEquals(Sent.Kept, sending.await())
        assertEquals(Sent.Kept, waiting.await())
        first.close()
        second.close()
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}
