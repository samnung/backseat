package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.NasReply
import app.backseat.protocol.NasRequest
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PingInfo
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.Connector
import app.backseat.remote.net.FileLink
import app.backseat.remote.net.Link
import app.backseat.remote.net.NasLink
import app.backseat.remote.net.NasLinkException
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.net.ServiceBrowser
import app.backseat.remote.pairing.MemorySecretStore
import app.backseat.remote.pairing.PairingStore
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * A list the fakes write to from one thread (the code under test) while a test reads it from another:
 * every change swaps in a new array, so a reader never sees one half done and never gets a
 * ConcurrentModificationException.
 */
@OptIn(ExperimentalAtomicApi::class)
class RecordList<T> : AbstractMutableList<T>() {
    private val items = AtomicReference<List<T>>(emptyList())

    private inline fun change(edit: (MutableList<T>) -> Unit) {
        while (true) {
            val old = items.load()
            val next = old.toMutableList().also(edit)
            if (items.compareAndSet(old, next)) return
        }
    }

    override val size: Int get() = items.load().size
    override fun get(index: Int): T = items.load()[index]
    override fun add(index: Int, element: T) = change { it.add(index, element) }
    override fun removeAt(index: Int): T { var gone: T? = null; change { gone = it.removeAt(index) }; @Suppress("UNCHECKED_CAST") return gone as T }
    override fun set(index: Int, element: T): T { var old: T? = null; change { old = it.set(index, element) }; @Suppress("UNCHECKED_CAST") return old as T }
    override fun iterator(): MutableIterator<T> = items.load().toMutableList().iterator()
}

fun <T> recordList() = RecordList<T>()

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
    val sent = recordList<Command>()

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
    val pinged = recordList<String>()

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

    /** Answers what is asked about the NAS; null: there is no such socket. */
    var nasAnswers: ((NasRequest) -> NasReply)? = null

    override suspend fun nas(host: String, pairing: Pairing): NasLink {
        val answers = nasAnswers ?: throw NasLinkException("none")
        return object : NasLink {
            override suspend fun ask(request: NasRequest) = answers(request)
            override fun close() = Unit
        }
    }
    val opened = recordList<String>()

    /** Each [open]: the host, the pairing it was given, and the id that host reported at that moment. */
    class Open(val host: String, val pairing: Pairing, val hostPlayer: String)
    val opens = recordList<Open>()
    val links = recordList<FakeLink>()
    val openTimes = recordList<Long>()
    var clock: () -> Long = { 0L }

    var libraryResult: LibraryResponse? = null
    var libraryDelayMs = 0L
    var libraryCalls = 0
    var thumbResult: ByteArray? = null
    var thumbDelayMs = 0L
    val thumbCalls = recordList<Pair<String, String>>()

    /** Each [pair]: the host and the code. */
    val pairCalls = recordList<Pair<String, String>>()
    val pairNames = recordList<String>()
    var pairOutcome: PairOutcome = PairOutcome.Failed
    var pairLatencyMs = 0L

    /** Set to make [pair] never return (until cancelled). */
    var pairHangs = false
    var pairsCancelled = 0

    fun playerAt(host: String): String = playerOf[host] ?: player

    /** What `/v3/files` hands out; without it no such session opens. */
    var fileLink: (() -> FileLink)? = null
    var fileOpens = 0

    override suspend fun files(host: String, pairing: Pairing): FileLink {
        fileOpens++
        return fileLink?.invoke() ?: error("no files")
    }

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

    override suspend fun pair(host: String, code: String, name: String, keep: (Pairing) -> Unit): PairOutcome {
        pairCalls += host to code
        pairNames += name
        try {
            if (pairHangs) awaitCancellation()
            delay(pairLatencyMs)
        } catch (e: CancellationException) {
            pairsCancelled++
            throw e
        }
        return pairOutcome.also { if (it is PairOutcome.Paired) keep(it.pairing) }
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
    val cameras = recordList<FakeCamera>()
    val cameraHosts = recordList<String>()
    val cameraPairings = recordList<Pairing>()
    val cameraOpenTimes = recordList<Long>()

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

    /** One per collection of [audio], in order. */
    val sounds = recordList<FakeCamera>()
    val soundHosts = recordList<String>()
    val soundPairings = recordList<Pairing>()
    val soundOpenTimes = recordList<Long>()

    override fun audio(host: String, pairing: Pairing): Flow<ByteArray> = flow {
        soundHosts += host
        soundPairings += pairing
        soundOpenTimes += clock()
        val socket = FakeCamera()
        sounds += socket
        emitAll(socket.frames)
    }
}

/** The phone's speaker: what it was given, in order. */
class FakeSoundOutput : SoundOutput {
    /** False during a phone call, or when the phone gives no speaker: then nothing is heard, the beep neither. */
    var speaking = true
    override var muted = false
    val played = recordList<Int>()
    var running = false
        private set
    var starts = 0
        private set
    var beeps = 0
        private set

    override fun start() {
        check(!running) { "started twice" }
        running = true
        starts++
    }

    override fun play(chunk: ByteArray): Boolean {
        check(running) { "played while stopped" }
        if (speaking) played += chunk.first().toInt()
        return speaking
    }

    override fun beep() {
        check(running) { "beeped while stopped" }
        if (speaking) beeps++
    }

    override fun stop() {
        running = false
    }
}

/** One `/v3/camera` or `/v3/audio` socket: the test pushes frames, closes it or breaks it. */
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

    val collectedAt = recordList<Long>()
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

class FakeHostStore(override var lastHost: String? = null) : HostStore

fun library(revision: Int) = LibraryResponse(revision = revision, continueVideoId = null, sections = emptyList())
