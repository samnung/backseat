package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Link
import app.backseat.remote.net.ServiceBrowser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow

class FakeLink : Link {
    private val incoming = Channel<Reply>(Channel.UNLIMITED)
    val sent = mutableListOf<Command>()

    /** True while someone collects [messages]; false once the collector went away or the link ended. */
    var collecting = false
        private set
    var closed = false
        private set

    override val messages: Flow<Reply> = flow {
        collecting = true
        try {
            for (m in incoming) emit(m)
        } finally {
            collecting = false
            closed = true
        }
    }

    override suspend fun send(command: Command) {
        if (!closed) sent += command
    }

    override suspend fun library(): LibraryResponse? = null

    override suspend fun thumb(videoId: String): ByteArray? = null

    fun push(message: Reply) {
        incoming.trySend(message)
    }

    fun push(state: PlayerState) = push(Reply.State(state))

    /** The remote end closes the socket. */
    fun close() {
        incoming.close()
    }
}

class FakeConnector : Connector {
    /** Hosts that answer a ping, after [pingLatencyMs]; the others time out. */
    var answering: Set<String> = emptySet()
    var pingLatencyMs = 0L

    /** Per-host answer times, overriding [pingLatencyMs] for the hosts listed. */
    var latencyOf: Map<String, Long> = emptyMap()

    /** The answer of a host listed in [answering] is `true`; with this set, such hosts answer `false` after the latency. */
    var answeringHostsSayNo = false

    /** Hosts listed in [answering] that answer `false` (refuse) after their latency. */
    var sayingNo: Set<String> = emptySet()

    /** Set to make every ping hang until cancelled. */
    var pingsHang = false
    val pinged = mutableListOf<String>()

    /** Set to make [open] throw. */
    var openError: Exception? = null

    /** Set to make [open] never return (until cancelled). */
    var openHangs = false

    /** Set to make [ping] throw, which a real connector never does. */
    var pingError: Exception? = null
    val opened = mutableListOf<String>()
    val links = mutableListOf<FakeLink>()
    val openTimes = mutableListOf<Long>()
    var clock: () -> Long = { 0L }

    var libraryResult: LibraryResponse? = null
    var libraryDelayMs = 0L
    var libraryCalls = 0
    var thumbResult: ByteArray? = null
    val thumbCalls = mutableListOf<Pair<String, String>>()

    override suspend fun ping(host: String, timeoutMs: Long): Boolean {
        pinged += host
        pingError?.let { pingError = null; throw it }
        if (pingsHang) awaitCancellation()
        if (host in answering) {
            delay(latencyOf[host] ?: pingLatencyMs)
            return !answeringHostsSayNo && host !in sayingNo
        }
        delay(timeoutMs)
        return false
    }

    override suspend fun open(host: String): Link {
        opened += host
        openTimes += clock()
        if (openHangs) awaitCancellation()
        openError?.let { throw it }
        return FakeLink().also { links += it }
    }

    override suspend fun library(host: String): LibraryResponse? {
        libraryCalls++
        delay(libraryDelayMs)
        return libraryResult
    }

    override suspend fun thumb(host: String, videoId: String): ByteArray? {
        thumbCalls += host to videoId
        return thumbResult
    }

    /** One per collection of [camera], in order. */
    val cameras = mutableListOf<FakeCamera>()
    val cameraHosts = mutableListOf<String>()
    val cameraOpenTimes = mutableListOf<Long>()

    /** Set to make the next collections of [camera] throw, as a socket that cannot be opened does. */
    var cameraError: Exception? = null

    override fun camera(host: String): Flow<ByteArray> = flow {
        cameraHosts += host
        cameraOpenTimes += clock()
        cameraError?.let { throw it }
        val socket = FakeCamera()
        cameras += socket
        emitAll(socket.frames)
    }
}

/** One `/camera` socket: the test pushes frames, closes it or breaks it. */
class FakeCamera {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)

    /** True while someone collects the socket; false once the collector went away or the socket ended. */
    var collecting = false
        private set
    var closed = false
        private set

    val frames: Flow<ByteArray> = flow {
        collecting = true
        try {
            for (f in incoming) emit(f)
        } finally {
            collecting = false
            closed = true
        }
    }

    fun push(frame: ByteArray) {
        incoming.trySend(frame)
    }

    /** The Android closes the socket. */
    fun close() {
        incoming.close()
    }

    /** The socket breaks. */
    fun fail(error: Exception = RuntimeException("connection reset")) {
        incoming.close(error)
    }
}

/**
 * Emits each of [found] at its time (ms after collection started), then ends as [end] says.
 * Records when it was collected and whether the collection was cancelled.
 */
class FakeServiceBrowser(
    private val found: List<Pair<Long, String>> = emptyList(),
    private val end: End = End.Hang,
    private val clock: () -> Long = { 0L },
) : ServiceBrowser {
    enum class End { Complete, Hang, Throw }

    val collectedAt = mutableListOf<Long>()
    var collecting = false
        private set
    var cancellations = 0
        private set

    override fun browse(): Flow<String> = flow {
        collectedAt += clock()
        collecting = true
        try {
            var now = 0L
            for ((at, host) in found) {
                delay(at - now)
                now = at
                emit(host)
            }
            when (end) {
                End.Complete -> Unit
                End.Hang -> awaitCancellation()
                End.Throw -> throw IllegalStateException("browse failed")
            }
        } catch (e: CancellationException) {
            cancellations++
            throw e
        } finally {
            collecting = false
        }
    }
}

class FakeHostStore(override var lastHost: String? = null, override var pairedPlayer: String? = null) : HostStore

fun library(revision: Int) = LibraryResponse(revision = revision, continueVideoId = null, sections = emptyList())
