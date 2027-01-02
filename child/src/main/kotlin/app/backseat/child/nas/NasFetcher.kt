package app.backseat.child.nas

import app.backseat.child.library.InboxTurn
import app.backseat.child.library.IncomingVideo
import app.backseat.child.library.OpenVideo
import app.backseat.child.library.VideoFiles
import app.backseat.child.library.VideoInbox
import app.backseat.protocol.KEEP_FREE_BYTES
import app.backseat.protocol.MARK_END_BYTES
import app.backseat.protocol.NasPlace
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasShow
import app.backseat.protocol.NasStatus
import app.backseat.protocol.NasWait
import app.backseat.protocol.isSafeVideoPath
import app.backseat.protocol.videoMark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Fetches the shows a parent wants from the NAS, with no remote around: one video at a time, going on where
 * it stopped, and only while [gate] has no objection. [again] says when to look at the NAS again: the phone has
 * joined a Wi-Fi network, or it is time to.
 *
 * Nothing here can disturb the player: whatever goes wrong ends up in [status].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NasFetcher(
    private val nas: Nas,
    private val store: NasStore,
    private val files: VideoFiles,
    private val inbox: VideoInbox,
    private val turn: InboxTurn,
    private val gate: Flow<NasWait?>,
    private val again: Flow<Unit>,
    private val io: CoroutineDispatcher,
    /** What shares files on this network now. */
    private val find: suspend () -> List<NasPlace> = { emptyList() },
    private val log: (String) -> Unit = {},
) {
    private val _status = MutableStateFlow(NasStatus())
    val status: StateFlow<NasStatus> = _status.asStateFlow()

    /** Asks [run] to start over; [fresh]: what is known of the NAS is out of date. */
    private data class Round(val number: Int, val fresh: Boolean)

    private val round = MutableStateFlow(Round(0, fresh = true))

    /** The videos of each show, once looked at; replaced as a whole. */
    @Volatile private var looked: Map<String, List<Episode>?> = emptyMap()
    @Volatile private var here = Here(emptyList())

    init {
        publish()
    }

    private fun startOver(fresh: Boolean) = round.update { Round(it.number + 1, fresh || looked.isEmpty() || null in looked.values) }

    suspend fun run(): Unit = coroutineScope {
        launch { again.collect { startOver(fresh = true) } }
        round.collectLatest { round ->
            var fresh = round.fresh
            var pause = FIRST_PAUSE
            if (!fresh) _status.update { it.copy(looking = false) } // a look that this round cut off
            while (true) {
                val before = store.memory
                try {
                    if (fresh) look()
                    fresh = false
                    fetchWhenAllowed()
                    return@collectLatest
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val problem = (e as? NasException)?.problem ?: NasProblem.Trouble
                    // The message of a NasException never names the user; of anything else, only the kind is logged.
                    log("nas: ${if (e is NasException) e.message else e.javaClass.simpleName}")
                    _status.update { it.copy(problem = problem, looking = false, fetching = null, wait = null) }
                    // A sign-in that was refused is not repeated by itself: a NAS may lock its user out.
                    if (problem == NasProblem.Refused || problem == NasProblem.Another) return@collectLatest
                    if (store.memory != before) pause = FIRST_PAUSE // it got somewhere
                    // A NAS that is off stays off for a while: trying on and on would keep the phone awake. [again] will tell.
                    if (pause > LAST_PAUSE) return@collectLatest
                    delay(pause)
                    pause *= 2
                    fresh = true
                }
            }
        }
    }

    // --- What a remote asks for. These block on the network, so they run on [io]. ---

    /** Looks at the NAS again if that was not done just now; for when a parent opens the screen. */
    fun opened() {
        if (status.value.fetching == null) startOver(fresh = true)
    }

    /** Throws [NasException]; then nothing has changed. */
    suspend fun signIn(account: NasAccount) = withContext(io) {
        val serverId = nas.connect(account, expected = null).use { it.list(""); it.serverId }
        change { old ->
            // A new password for the same place: what was wanted stays.
            if (old?.serverId == serverId && old.account.share.equals(account.share, ignoreCase = true)) old.copy(account = account)
            else NasMemory(account, serverId)
        }
        startOver(fresh = true)
    }

    /** The folders in [path]; null without a sign-in. */
    suspend fun folders(path: String): List<String>? = withContext(io) {
        val memory = store.memory ?: return@withContext null
        if (!isSafe(path)) throw NasException(NasProblem.NoFolder)
        nas.connect(memory.account, memory.serverId).use { session ->
            session.list(path).filter { it.folder && !it.name.startsWith('.') }.map { it.name }.sortedWith(::inOrder)
        }
    }

    fun use(path: String) {
        if (!isSafe(path)) return
        change(half = false) { it?.copy(root = path, wanted = if (it.root == path) it.wanted else emptyMap()) }
        looked = emptyMap()
        _status.update { it.copy(looking = store.memory?.root != null) } // at once, or it would seem that there are no shows
        startOver(fresh = true)
    }

    fun want(show: String, wanted: Boolean) {
        if ('/' in show || !isSafe(show) || show.isEmpty()) return
        change(half = wanted) { memory ->
            memory?.copy(wanted = if (wanted) memory.wanted + (show to memory.wanted[show].orEmpty()) else memory.wanted - show)
        }
        // A look under way goes on: what is wanted is only read after it, and starting over would leave it half done.
        if (!status.value.looking) startOver(fresh = false)
    }

    fun forget() {
        change { null }
        looked = emptyMap()
        startOver(fresh = true)
    }

    private fun isSafe(path: String) = path.isEmpty() || isSafeVideoPath(path, "a")

    /** [half]: what is here of the video being fetched still counts. */
    @Synchronized
    private fun change(half: Boolean = true, how: (NasMemory?) -> NasMemory?) {
        val before = store.memory
        val after = how(before)
        if (after != before) store.memory = after
        _status.update { it.copy(problem = null) }
        publish(half)
    }

    /** Tells the remotes what is known. */
    private fun publish(half: Boolean = true) {
        val memory = store.memory
        val looked = looked
        val names = (looked.keys + memory?.wanted?.keys.orEmpty()).sortedWith(::inOrder)
        _status.update { now ->
            if (memory == null) NasStatus() else now.copy(
                fetchedBytes = if (half) now.fetchedBytes else 0, fetchingBytes = if (half) now.fetchingBytes else 0,
                address = memory.account.address, share = memory.account.share, root = memory.root,
                roomBytes = maxOf(0, inbox.freeBytes() - KEEP_FREE_BYTES),
                shows = if (memory.root == null) emptyList() else names.map { show ->
                    val episodes = looked[show]
                    val settled = memory.wanted[show].orEmpty()
                    val left = episodes.orEmpty().filterNot { it.key in settled || here.has(it) }
                    NasShow(
                        show, episodes?.size, episodes.orEmpty().sumOf { it.bytes }, left.sumOf { it.bytes },
                        have = episodes.orEmpty().size - left.size, wanted = show in memory.wanted,
                    )
                },
            )
        }
    }

    // --- The work ---

    private suspend fun look() {
        val memory = store.memory ?: return
        val root = memory.root ?: return
        if (gate.first() == NasWait.NoWifi) {
            _status.update { it.copy(looking = false) }
            return // see [fetchWhenAllowed]
        }
        _status.update { it.copy(looking = true, problem = null) }
        withContext(io) {
            here = Here(files.entries())
            val context = currentCoroutineContext()
            connectWhereverItIs(memory).use { session ->
                val shows = session.list(root).filter { it.folder && isSafeVideoPath(it.name, "a") }.map { it.name }.sortedWith(::inOrder)
                looked = shows.associateWith { looked[it] }
                publish()
                for (show in shows.sortedByDescending { it in memory.wanted }) { // a stable sort: otherwise by name
                    val episodes = session.episodes(root, show) { context.ensureActive() }
                    looked = looked + (show to episodes)
                    publish()
                }
            }
        }
        _status.update { it.copy(looking = false) }
    }

    /** A router may give the NAS another address; it is still known by its id, which it tells before the sign-in. */
    private suspend fun connectWhereverItIs(memory: NasMemory): NasSession = try {
        nas.connect(memory.account, memory.serverId)
    } catch (e: NasException) {
        if (e.problem != NasProblem.NotFound && e.problem != NasProblem.Another) throw e
        val moved = find().map { it.address }.filter { it != memory.account.address }.firstNotNullOfOrNull { address ->
            val account = memory.account.copy(address = address)
            try {
                nas.connect(account, memory.serverId).also { change { now -> if (now == memory) now.copy(account = account) else now } }
            } catch (_: NasException) {
                null
            }
        }
        moved ?: throw e
    }

    /** Returns once there is nothing left to fetch, or no room for it. */
    private suspend fun fetchWhenAllowed() {
        if (store.memory?.root != null && (looked.isEmpty() || null in looked.values) && gate.first() == NasWait.NoWifi) {
            // The NAS has not been looked at: to say that there is nothing to do would be wrong.
            _status.update { it.copy(wait = NasWait.NoWifi, fetching = null) }
            gate.first { it != NasWait.NoWifi }
            startOver(fresh = true)
            return
        }
        if (next() == null) {
            _status.update { it.copy(wait = null, fetching = null, missingBytes = 0) }
            return
        }
        gate.distinctUntilChanged().mapLatest { wait ->
            _status.update { it.copy(wait = wait, fetching = null) }
            if (wait != null) return@mapLatest false
            delay(SETTLE) // a video that ended is often followed by another
            withContext(io) { fetchAll() }
            true
        }.first { it }
    }

    /** The next video to see to, and its show. */
    private fun next(skip: Set<String> = emptySet()): Pair<String, Episode>? {
        val wanted = store.memory?.wanted.orEmpty()
        for (show in wanted.keys.sortedWith(::inOrder)) {
            looked[show]?.find { it.key !in wanted.getValue(show) && it.key !in skip }?.let { return show to it }
        }
        return null
    }

    private suspend fun fetchAll() {
        val memory = store.memory ?: return
        val skip = HashSet<String>()
        nas.connect(memory.account, memory.serverId).use { session ->
            here = Here(files.entries())
            while (true) {
                currentCoroutineContext().ensureActive()
                val (show, episode) = next(skip) ?: break
                val mark = session.open(episode.path).use { markOf(it, episode.bytes) }
                val outcome = if (here.has(mark)) Outcome.Settled else fetch(session, show, episode, mark)
                when (outcome) {
                    Outcome.Settled -> settle(show, episode)
                    Outcome.Wrong -> skip += episode.key // looked at again in the next round
                    Outcome.NoRoom -> break
                }
            }
        }
        _status.update { it.copy(fetching = null, wait = null, fetchedBytes = 0, fetchingBytes = 0) }
        publish()
    }

    private enum class Outcome { Settled, Wrong, NoRoom }

    /** This video need not be fetched any more: it is here, or cannot be. */
    private fun settle(show: String, episode: Episode) = change(half = false) { memory ->
        val settled = memory?.wanted?.get(show) ?: return@change memory // not wanted any more
        memory.copy(wanted = memory.wanted + (show to settled + episode.key))
    }

    private suspend fun fetch(session: NasSession, show: String, episode: Episode, mark: String): Outcome {
        while (true) {
            takeTurn()
            try {
                val video = openAt(mark, episode) ?: return Outcome.Settled // not a video to Android
                video.use {
                    val missing = KEEP_FREE_BYTES + episode.bytes - video.have - inbox.freeBytes()
                    _status.update { it.copy(missingBytes = maxOf(0, missing)) }
                    if (missing > 0) return Outcome.NoRoom
                    _status.update { it.copy(fetching = show, file = episode.name, fetchedBytes = video.have, fetchingBytes = episode.bytes, wait = null) }
                    if (copy(session, episode, video)) {
                        val now = session.entry(episode.path)
                        val right = now?.bytes == episode.bytes && now.changed == episode.changed && markOf(video, episode.bytes) == mark
                        if (right) video.keep() else video.discard()
                        return if (right) Outcome.Settled else Outcome.Wrong
                    }
                }
            } finally {
                turn.unlock()
            }
        }
    }

    /** Waits for the inbox, and lets a remote have it first. */
    private suspend fun takeTurn() {
        while (turn.awaited.value > 0 || !turn.tryLock()) {
            _status.update { it.copy(wait = NasWait.Remote, fetching = null) }
            delay(1.seconds)
        }
    }

    private suspend fun openAt(mark: String, episode: Episode): IncomingVideo? {
        val video = inbox.open(mark, episode.folder, episode.name) ?: return null
        if (video.have <= episode.bytes) return video
        video.discard() // more than all of it: not this video
        video.close()
        return inbox.open(mark, episode.folder, episode.name)
    }

    /** False when a remote wants the inbox; what is here of the video stays. */
    private suspend fun copy(session: NasSession, episode: Episode, video: IncomingVideo): Boolean {
        session.open(episode.path).use { source ->
            while (video.have < episode.bytes) {
                yield() // ends here when something else is to go on; reading only blocks
                if (turn.awaited.value > 0) return false
                val piece = source.read(video.have, minOf(PIECE_BYTES.toLong(), episode.bytes - video.have).toInt())
                if (piece.isEmpty()) return true // it became shorter; the check afterwards sees that
                video.add(piece)
                _status.update { it.copy(fetchedBytes = video.have) }
            }
        }
        return true
    }

    private fun markOf(video: OpenVideo, bytes: Long) =
        videoMark(bytes, video.read(0, MARK_END_BYTES), video.read(maxOf(0, bytes - MARK_END_BYTES), MARK_END_BYTES))

    private companion object {
        const val PIECE_BYTES = 1024 * 1024
        val SETTLE = 10.seconds
        val FIRST_PAUSE = 30.seconds
        val LAST_PAUSE = 8.minutes
    }
}
