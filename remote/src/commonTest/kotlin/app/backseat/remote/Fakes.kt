package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PingInfo
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.Connector
import app.backseat.remote.net.Link
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.net.ServiceBrowser
import app.backseat.remote.pairing.MemorySecretStore
import app.backseat.remote.pairing.PairingStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow

/** The id the fake players report unless a test says otherwise. */
const val PLAYER_ID = "00112233445566aa"
const val OTHER_PLAYER_ID = "ffeeddccbbaa9988"

/** A pairing with [player]; [key] tells two pairings with the same player apart. */
fun pairingWith(player: String = PLAYER_ID, remote: String = "0123456789abcdef", key: Int = 1) =
    Pairing(player, remote, ByteArray(32) { key.toByte() })

fun pairingStore(pairing: Pairing? = null) = PairingStore(MemorySecretStore()).apply { this.pairing = pairing }

/** One control link of [host]; its library and thumbnails are what [connector] is set to give. */
class FakeLink(private val host: String = "", private val connector: FakeConnector? = null) : Link {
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

    override suspend fun library(): LibraryResponse? = connector?.linkLibrary(host)

    override suspend fun thumb(videoId: String): ByteArray? = connector?.linkThumb(host, videoId)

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

    /** With this set, hosts listed in [answering] answer like something that is not a player (null) after the latency. */
    var answeringHostsSayNo = false

    /** Hosts listed in [answering] that answer like something that is not a player, after their latency. */
    var sayingNo: Set<String> = emptySet()

    /** The id an answering host reports, unless it is listed in [playerOf]. */
    var player: String = PLAYER_ID
    var playerOf: Map<String, String> = emptyMap()

    /** Whether the answering players are in pairing mode, and the protocol they speak. */
    var pairingOpen = false
    var protocol = PROTOCOL_VERSION

    /** Set to make every ping hang until cancelled. */
    var pingsHang = false
    val pinged = mutableListOf<String>()

    /** Set to make [open] throw. */
    var openError: Exception? = null

    /** Set to make [open] never return (until cancelled). */
    var openHangs = false

    /** How long [open] takes before it answers. */
    var openLatencyMs = 0L

    /** The error [open] throws for a given pairing, before [openError]. */
    var openErrorOf: (Pairing) -> Exception? = { null }

    /** Set to make [ping] throw, which a real connector never does. */
    var pingError: Exception? = null
    val opened = mutableListOf<String>()

    /** Each [open]: the host, the pairing it was given, and the id that host reported at that moment. */
    class Open(val host: String, val pairing: Pairing, val hostPlayer: String)
    val opens = mutableListOf<Open>()
    val links = mutableListOf<FakeLink>()
    val openTimes = mutableListOf<Long>()
    var clock: () -> Long = { 0L }

    var libraryResult: LibraryResponse? = null
    var libraryDelayMs = 0L
    var libraryCalls = 0
    var thumbResult: ByteArray? = null
    var thumbDelayMs = 0L
    val thumbCalls = mutableListOf<Pair<String, String>>()

    /** Each [pair]: the host and the code. */
    val pairCalls = mutableListOf<Pair<String, String>>()
    val pairNames = mutableListOf<String>()
    var pairOutcome: PairOutcome = PairOutcome.Failed
    var pairLatencyMs = 0L

    /** Set to make [pair] never return (until cancelled). */
    var pairHangs = false
    var pairsCancelled = 0

    fun playerAt(host: String): String = playerOf[host] ?: player

    override suspend fun ping(host: String, timeoutMs: Long): PingInfo? {
        pinged += host
        pingError?.let { pingError = null; throw it }
        if (pingsHang) awaitCancellation()
        if (host in answering) {
            delay(latencyOf[host] ?: pingLatencyMs)
            if (answeringHostsSayNo || host in sayingNo) return null
            return PingInfo(protocol = protocol, player = playerAt(host), pairing = pairingOpen)
        }
        delay(timeoutMs)
        return null
    }

    override suspend fun pair(host: String, code: String, name: String): PairOutcome {
        pairCalls += host to code
        pairNames += name
        try {
            if (pairHangs) awaitCancellation()
            delay(pairLatencyMs)
        } catch (e: CancellationException) {
            pairsCancelled++
            throw e
        }
        return pairOutcome
    }

    override suspend fun open(host: String, pairing: Pairing): Link {
        opened += host
        opens += Open(host, pairing, playerAt(host))
        openTimes += clock()
        if (openHangs) awaitCancellation()
        delay(openLatencyMs)
        (openErrorOf(pairing) ?: openError)?.let { throw it }
        return FakeLink(host, this).also { links += it }
    }

    internal suspend fun linkLibrary(host: String): LibraryResponse? {
        libraryCalls++
        delay(libraryDelayMs)
        return libraryResult
    }

    internal suspend fun linkThumb(host: String, videoId: String): ByteArray? {
        thumbCalls += host to videoId
        delay(thumbDelayMs)
        return thumbResult
    }

    /** One per collection of [camera], in order. */
    val cameras = mutableListOf<FakeCamera>()
    val cameraHosts = mutableListOf<String>()
    val cameraPairings = mutableListOf<Pairing>()
    val cameraOpenTimes = mutableListOf<Long>()

    /** Set to make the next collections of [camera] throw, as a socket that cannot be opened does. */
    var cameraError: Exception? = null

    override fun camera(host: String, pairing: Pairing): Flow<ByteArray> = flow {
        cameraHosts += host
        cameraPairings += pairing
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
