package app.backseat.remote.videos

import app.backseat.protocol.FileEntry
import app.backseat.protocol.PlayerState
import app.backseat.protocol.isSafeVideoPath
import app.backseat.remote.WifiTarget
import app.backseat.remote.net.Connector
import app.backseat.remote.net.FileLink
import kotlinx.coroutines.awaitCancellation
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
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** Whether the parent wants the videos copied; [wanted] is null until they were asked. Kept between runs. */
interface SyncChoice {
    var wanted: Boolean?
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

    /** The first time: [count] videos of [bytes] would be copied, if the parent agrees ([VideoSync.choose]). */
    data class Ask(val count: Int, val bytes: Long) : SyncStatus

    /** The [number]th of [of] videos, [copied] of [bytes] of all of them. */
    data class Copying(val number: Int, val of: Int, val copied: Long, val bytes: Long) : SyncStatus

    /** This phone has every video of the player. */
    data object Same : SyncStatus

    /** The next video would leave this phone without room to work; [missing] bytes more are needed. */
    data class NoRoom(val missing: Long) : SyncStatus

    /** Something went wrong; it is tried again soon. */
    data object Trouble : SyncStatus
}

/** Whether to copy now, and from where. */
sealed interface SyncGate {
    data class Closed(val why: SyncWait) : SyncGate

    /** [revision] is the player's library's: a new one means to look again. */
    data class Open internal constructor(internal val target: WifiTarget, val revision: Int) : SyncGate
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
        else -> SyncGate.Open(wifi, player.libraryRevision)
    }
}

/**
 * Copies to this phone what the player has and this phone does not. Only ever adds. One video at a time,
 * smallest first, going on where an earlier copy stopped; [run] lives as long as the app is in front.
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

    private val _now = MutableStateFlow(false)

    /** The parent asked for a copy over the hotspot; for this run only. */
    internal val now: StateFlow<Boolean> = _now.asStateFlow()

    fun choose(on: Boolean) {
        choice.wanted = on
        _wanted.value = on
    }

    fun copyNow() {
        _now.value = true
    }

    /** Copies whenever [gate] is open, until cancelled. Throws nothing but cancellation. */
    internal suspend fun run(gate: Flow<SyncGate>) {
        try {
            combine(gate, wanted) { g, w -> g to w }.distinctUntilChanged().collectLatest { (gate, wanted) ->
                when {
                    wanted == false -> _status.value = SyncStatus.Off
                    gate is SyncGate.Closed -> _status.value = SyncStatus.Waiting(gate.why)
                    gate is SyncGate.Open -> copyFrom(gate.target, agreed = wanted == true)
                }
            }
        } finally {
            _now.value = false
            _status.value = SyncStatus.Waiting(SyncWait.NoWifi)
        }
    }

    private suspend fun copyFrom(target: WifiTarget, agreed: Boolean) {
        /** Videos whose copy came out wrong twice; left alone until the gate opens anew. */
        val hopeless = HashSet<String>()
        while (true) {
            if (_status.value !is SyncStatus.NoRoom) _status.value = SyncStatus.Looking
            val pause = try {
                withContext(work) { copyAll(target, agreed, hopeless) }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                _status.value = SyncStatus.Trouble
                retryMs
            }
            if (pause == null) awaitCancellation()
            delay(pause)
        }
    }

    /** How long to wait before looking again; null when there is nothing left to do. */
    private suspend fun copyAll(target: WifiTarget, agreed: Boolean, hopeless: MutableSet<String>): Long? {
        val link = connector.files(target.host, target.pairing)
        try {
            val there = link.list().filter { isSafeVideoPath(it.folder, it.name) }.distinctBy { it.mark }
            phone.refresh()
            val here = phone.videos.value.orEmpty().mapTo(HashSet()) { it.mark }
            phone.discardOthers(there.mapTo(HashSet()) { it.mark })
            val missing = there.filter { it.mark !in here && it.mark !in hopeless }.sortedBy { it.bytes }
            if (missing.isEmpty()) {
                _status.value = if (hopeless.isEmpty()) SyncStatus.Same else SyncStatus.Trouble
                return null
            }
            val all = missing.sumOf { it.bytes }
            if (!agreed) {
                _status.value = SyncStatus.Ask(missing.size, all)
                return null
            }
            var before = 0L
            missing.forEachIndexed { index, entry ->
                val short = KEEP_FREE_BYTES + entry.bytes - phone.copied(entry.mark) - phone.freeBytes()
                if (short > 0) {
                    _status.value = SyncStatus.NoRoom(short) // the smallest one left: no other fits either
                    return roomRetryMs
                }
                val done = before
                val whole = (1..2).any { copy(link, entry) { copied -> _status.value = SyncStatus.Copying(index + 1, missing.size, done + copied, all) } }
                if (!whole) hopeless += entry.mark
                before += entry.bytes
            }
            return 0 // look once more: something may have been added or lost meanwhile
        } finally {
            link.close()
        }
    }

    /** True when the whole video arrived and is among this phone's; false when what arrived was not it, and is gone. */
    private suspend fun copy(link: FileLink, entry: FileEntry, onCopied: (Long) -> Unit): Boolean {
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

    internal companion object {
        /** What stays free on this phone after any copy. */
        const val KEEP_FREE_BYTES = 1_000_000_000L
    }
}
