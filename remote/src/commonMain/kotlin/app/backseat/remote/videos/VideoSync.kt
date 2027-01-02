package app.backseat.remote.videos

import app.backseat.protocol.FileEntry
import app.backseat.protocol.KEEP_FREE_BYTES
import app.backseat.protocol.PlayerState
import app.backseat.protocol.isSafeVideoPath
import app.backseat.remote.WifiTarget
import app.backseat.remote.net.Connector
import app.backseat.remote.net.FileLink
import app.backseat.remote.net.Sent
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** Whether the parent wants the videos copied; [wanted] is null until they were asked. Kept between runs. */
interface SyncChoice {
    var wanted: Boolean?

    /** The marks of the videos that are not to be copied to this phone. */
    var skipped: Set<String>
}

/** A video the player has and this phone has not; [skipped]: nor is it to have it. */
data class PlayerVideo(val id: String, val mark: String, val folder: String, val name: String, val bytes: Long, val skipped: Boolean) {
    val title: String get() = name.substringBeforeLast('.').ifEmpty { name }
}

/** Why nothing is being copied now. */
enum class SyncWait {
    /** No player, or only over Bluetooth. */
    NoWifi,

    /** The player's app is older than this one. */
    OldPlayer,

    /** A video plays on the player, the child sleeps, or the camera or the sound is on. */
    Busy,

    /** On this phone's hotspot: only when the parent says so ([VideoSync.copyNow]). */
    Hotspot,
    PlayerBattery,
    PhoneBattery,
}

sealed interface SyncStatus {
    /** Turned off. */
    data object Off : SyncStatus

    data class Waiting(val why: SyncWait) : SyncStatus

    /** Finding out what the player has. */
    data object Looking : SyncStatus

    /**
     * The first time, if the parent agrees ([VideoSync.choose]): [count] videos of [bytes] would be copied
     * from the player, and [toPlayer] of [bytesToPlayer] to it.
     */
    data class Ask(val count: Int, val bytes: Long, val toPlayer: Int = 0, val bytesToPlayer: Long = 0) : SyncStatus

    /** The [number]th of [of] videos, both ways together, [copied] of [bytes] of all of them; this one [toPlayer] or from it. */
    data class Copying(val number: Int, val of: Int, val copied: Long, val bytes: Long, val toPlayer: Boolean = false) : SyncStatus

    /** Both phones have the same videos, but for [skipped] of the player's that are not wanted here. */
    data class Same(val skipped: Int = 0) : SyncStatus

    /** The next video would leave this phone, or the player, without room to work; [missing] bytes more are needed. */
    data class NoRoom(val missing: Long, val onPlayer: Boolean = false) : SyncStatus

    /**
     * Something went wrong. A lost connection is tried again soon; videos that came out wrong twice or that
     * the player refused are left alone until the gate opens anew.
     */
    data object Trouble : SyncStatus
}

/** Whether to copy now, and from where. */
sealed interface SyncGate {
    data class Closed(val why: SyncWait) : SyncGate

    /** [takes]: the player also takes videos in. */
    data class Open internal constructor(internal val target: WifiTarget, val takes: Boolean) : SyncGate
}

/** The player's battery may be copied from down to this level while it is not charging; the same holds for this phone. */
const val SYNC_BATTERY_PERCENT = 20

/** This phone's own hotspot, as the iPhone numbers it, or the interface behind it. */
private fun onHotspot(host: String) = host.startsWith("172.20.10.") || "%bridge" in host

/**
 * Copying must never make a video stutter or delay the picture and the sound of a sleeping child, so
 * anything going on at the player closes the gate. [listening] is this phone's own sound.
 */
internal fun syncGate(
    player: PlayerState?,
    wifi: WifiTarget?,
    listening: Boolean,
    hotspotToo: Boolean,
    powered: Boolean,
): SyncGate {
    fun closed(why: SyncWait) = SyncGate.Closed(why)
    val level = player?.batteryPercent
    return when {
        player == null || wifi == null -> closed(SyncWait.NoWifi)
        !player.filesAvailable -> closed(SyncWait.OldPlayer)
        player.playing || player.sleeping || player.cameraOn || listening -> closed(SyncWait.Busy)
        onHotspot(wifi.host) && !hotspotToo -> closed(SyncWait.Hotspot)
        level != null && level <= SYNC_BATTERY_PERCENT && !player.charging -> closed(SyncWait.PlayerBattery)
        !powered -> closed(SyncWait.PhoneBattery)
        else -> SyncGate.Open(wifi, player.takesFiles)
    }
}

/**
 * Keeps the same videos on both phones: copies to this phone what only the player has, and to the player
 * what only this phone has. Only ever adds. One video at a time, smallest first, going on where an earlier
 * copy stopped; [run] lives as long as the app is in front.
 */
class VideoSync(
    private val connector: Connector,
    val phone: PhoneVideos,
    private val choice: SyncChoice,
    /** Network and sealing work, away from the UI thread. */
    private val work: CoroutineContext,
    /** This phone is charging, or has battery to spare. */
    internal val powered: () -> Boolean,
    private val retryMs: Long = 5_000,
    private val roomRetryMs: Long = 60_000,
) {
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Waiting(SyncWait.NoWifi))
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _wanted = MutableStateFlow(choice.wanted)

    /** Null until the parent was asked. */
    val wanted: StateFlow<Boolean?> = _wanted.asStateFlow()

    private val skipped = MutableStateFlow(choice.skipped)

    /** What the player had when it was last asked, in its own order; null before that. */
    private val there = MutableStateFlow<List<FileEntry>?>(null)

    /** The player's videos that are not on this phone, as far as is known; to choose from ([skip]). */
    val playerOnly: Flow<List<PlayerVideo>> = combine(there, phone.videos, skipped) { there, here, skipped ->
        val marksHere = here.orEmpty().mapTo(HashSet()) { it.mark }
        there.orEmpty().filter { it.mark !in marksHere && isSafeVideoPath(it.folder, it.name) }.distinctBy { it.mark }
            .map { PlayerVideo(it.id, it.mark, it.folder, it.name, it.bytes, skipped = it.mark in skipped) }
    }.distinctUntilChanged()

    private val _now = MutableStateFlow(false)

    /** The parent asked for a copy over the hotspot; for this run only. */
    internal val now: StateFlow<Boolean> = _now.asStateFlow()

    fun choose(on: Boolean) {
        choice.wanted = on
        _wanted.value = on
    }

    /**
     * Whether the videos of [marks] are to stay off this phone. What was copied of them already is dropped;
     * a whole one stays until it is removed ([remove]).
     */
    fun skip(marks: Collection<String>, on: Boolean) {
        val next = if (on) skipped.value + marks else skipped.value - marks.toSet()
        if (next == skipped.value) return
        choice.skipped = next
        skipped.value = next
    }

    /** Takes [video] away from this phone for good: it is not copied here again unless the parent asks. */
    suspend fun remove(video: PhoneVideo) {
        // Remembered before the file goes, but looked at again only after: then the video is among the skipped ones.
        val next = skipped.value + video.mark
        choice.skipped = next
        phone.delete(video)
        skipped.value = next
    }

    fun copyNow() {
        _now.value = true
    }

    /**
     * Copies whenever [gate] is open, until cancelled; looks again when the player's library has a new
     * [revision] or this phone a new video. Throws nothing but cancellation.
     */
    internal suspend fun run(gate: Flow<SyncGate>, revision: Flow<Int?>) {
        try {
            // A changed choice starts over: the copy under way may be the one no longer wanted, and any other goes on where it was.
            combine(gate, wanted, skipped, ::Triple).distinctUntilChanged().collectLatest { (gate, wanted, skipped) ->
                when {
                    wanted == false -> _status.value = SyncStatus.Off
                    gate is SyncGate.Closed -> _status.value = SyncStatus.Waiting(gate.why)
                    gate is SyncGate.Open -> copyFrom(gate, agreed = wanted == true, skipped, revision)
                }
            }
        } finally {
            _now.value = false
            _status.value = SyncStatus.Waiting(SyncWait.NoWifi)
        }
    }

    /** What there was to look at when it was last looked at. */
    private class Looked(val revision: Int?, val marks: Set<String>)

    private suspend fun copyFrom(open: SyncGate.Open, agreed: Boolean, skipped: Set<String>, revision: Flow<Int?>) {
        /** Videos whose copy came out wrong twice, or that the player refused; left alone until the gate opens anew. */
        val hopeless = HashSet<String>()
        while (true) {
            if (_status.value !is SyncStatus.NoRoom) _status.value = SyncStatus.Looking
            val looked = Looked(revision.first(), marksHere())
            val pause = try {
                withContext(work) { copyAll(open, agreed, skipped, hopeless) }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                _status.value = SyncStatus.Trouble
                retryMs
            }
            if (pause == null) somethingNew(revision, looked) else delay(pause)
        }
    }

    private fun marksHere(): Set<String> = phone.videos.value.orEmpty().mapTo(HashSet()) { it.mark }

    /** A video taken away here is not something new. */
    private suspend fun somethingNew(revision: Flow<Int?>, looked: Looked) {
        combine(revision, phone.videos) { r, videos -> r != looked.revision || videos.orEmpty().any { it.mark !in looked.marks } }.first { it }
    }

    private sealed interface Task {
        val mark: String
        val bytes: Long

        class Fetch(val entry: FileEntry) : Task {
            override val mark get() = entry.mark
            override val bytes get() = entry.bytes
        }

        class Send(val video: PhoneVideo) : Task {
            override val mark get() = video.mark
            override val bytes get() = video.bytes
        }
    }

    /** How long to wait before looking again; null when there is nothing left to do until something is new. */
    private suspend fun copyAll(open: SyncGate.Open, agreed: Boolean, skipped: Set<String>, hopeless: MutableSet<String>): Long? {
        val link = connector.files(open.target.host, open.target.pairing)
        try {
            val there = link.list()
            phone.refresh()
            this.there.value = there
            val here = phone.videos.value.orEmpty()
            val marksThere = there.mapTo(HashSet()) { it.mark }
            val marksHere = here.mapTo(HashSet()) { it.mark }
            phone.discardOthers(marksThere - skipped)
            val lacking = there.filter { it.mark !in marksHere && isSafeVideoPath(it.folder, it.name) }.distinctBy { it.mark }
            val fetch = lacking.filter { it.mark !in skipped }.map { Task.Fetch(it) }
            val send = if (open.takes) here.filter { it.mark !in marksThere && it.bytes > 0 }.distinctBy { it.mark }.map { Task.Send(it) } else emptyList()
            val tasks = (fetch + send).filter { it.mark !in hopeless }.sortedBy { it.bytes }
            if (tasks.isEmpty()) {
                _status.value = if (hopeless.isEmpty()) SyncStatus.Same(lacking.size - fetch.size) else SyncStatus.Trouble
                return null
            }
            if (!agreed) {
                _status.value = SyncStatus.Ask(fetch.size, fetch.sumOf { it.bytes }, send.size, send.sumOf { it.bytes })
                return null
            }
            val all = tasks.sumOf { it.bytes }
            var before = 0L
            // Set once a phone is full. The tasks go by size, so nothing more is sent to a full player; here,
            // one partly copied before may still fit.
            var fullHere: SyncStatus.NoRoom? = null
            var fullThere: SyncStatus.NoRoom? = null
            tasks.forEachIndexed { index, task ->
                val done = before
                fun say(copied: Long) {
                    _status.value = SyncStatus.Copying(index + 1, tasks.size, done + copied, all, toPlayer = task is Task.Send)
                }
                when (task) {
                    is Task.Fetch -> {
                        val short = KEEP_FREE_BYTES + task.bytes - phone.copied(task.mark) - phone.freeBytes()
                        if (short > 0) fullHere = fullHere ?: SyncStatus.NoRoom(short)
                        else if ((1..2).none { fetch(link, task.entry, ::say) }) hopeless += task.mark
                    }
                    is Task.Send -> if (fullThere == null) {
                        when (val sent = send(link, task.video, ::say)) {
                            Sent.Kept -> Unit
                            is Sent.Full -> fullThere = SyncStatus.NoRoom(sent.missing, onPlayer = true)
                            Sent.Wrong, Sent.Refused -> hopeless += task.mark
                        }
                    }
                }
                before += task.bytes
            }
            (fullHere ?: fullThere)?.let {
                _status.value = it
                return roomRetryMs
            }
            return 0 // look once more: something may have been added or lost meanwhile
        } finally {
            link.close()
        }
    }

    /** What the player says of it, after a second try if the first came out wrong. */
    private suspend fun send(link: FileLink, video: PhoneVideo, onCopied: (Long) -> Unit): Sent = phone.read(video) { sha256, read ->
        val entry = FileEntry(id = "", video.mark, video.folder, video.name, video.bytes)
        val first = link.send(entry, sha256, read, onCopied)
        if (first == Sent.Wrong) link.send(entry, sha256, read, onCopied) else first
    }

    /** True when the whole video arrived and is among this phone's; false when what arrived was not it, and is gone. */
    private suspend fun fetch(link: FileLink, entry: FileEntry, onCopied: (Long) -> Unit): Boolean {
        var copied = phone.copied(entry.mark)
        if (copied > entry.bytes) {
            phone.discard(entry.mark)
            copied = 0
        }
        onCopied(copied)
        if (copied < entry.bytes) {
            phone.append(entry.mark) { add ->
                link.pieces(entry.id, copied).collect { piece ->
                    add(piece)
                    copied += piece.size
                    onCopied(copied)
                }
            }
        }
        return phone.finish(entry, link.sum(entry.id))
    }
}
