package app.backseat.remote.net

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PingInfo
import app.backseat.protocol.Reply
import app.backseat.protocol.secure.Pairing
import kotlinx.coroutines.flow.Flow

/**
 * One open session with the player. [messages] is collected once; it completes when the connection
 * closes for any reason, and cancelling the collector closes it.
 */
interface Link {
    /** The player's states and errors; answers to [library] and [thumb] are not among them. */
    val messages: Flow<Reply>

    /** Does nothing when the connection is closed. */
    suspend fun send(command: Command)

    /** The library, asked for on this link; null when it cannot be had. */
    suspend fun library(): LibraryResponse?

    /** The picture of [videoId], asked for on this link; null when there is none or it cannot be had. */
    suspend fun thumb(videoId: String): ByteArray?
}

interface Connector {
    /** What [host] says on `/v3/ping`; null when it does not answer like a player does. Never throws. */
    suspend fun ping(host: String, timeoutMs: Long): PingInfo?

    /**
     * One pairing exchange with the player at [host], introducing this remote as [name]: a connection
     * that cannot be opened is [PairOutcome.Failed]. The pairing goes to [keep] once the player has
     * closed the exchange (it has stored this remote by then) or a short wait for that is over, before
     * [PairOutcome.Paired] is returned; and also when this is cancelled after the exchange made it, so a
     * remote the player may hold is never lost. Never twice. Throws only
     * [IllegalArgumentException], for a [code] that is not six digits or a [name] that is not 1 to 64
     * bytes of UTF-8.
     */
    suspend fun pair(host: String, code: String, name: String, keep: (Pairing) -> Unit = {}): PairOutcome

    /**
     * The control session on `/v3/control`, its handshake done with [pairing]. Throws
     * [NotPairedException] when the player does not know this remote, and something else when the
     * connection cannot be opened or the handshake fails.
     */
    suspend fun open(host: String, pairing: Pairing): Link

    /**
     * The `/v3/camera` session with [pairing]: one JPEG per item, as they come. Collecting opens the
     * socket and does the handshake, and throws when either fails ([NotPairedException] when the
     * player does not know this remote); the flow completes when the socket closes, and cancelling
     * the collector closes it.
     */
    fun camera(host: String, pairing: Pairing): Flow<ByteArray>

    /** The `/v3/audio` session with [pairing], one piece of sound per item; otherwise as [camera]. */
    fun audio(host: String, pairing: Pairing): Flow<ByteArray>

    /** The `/v3/files` session with [pairing]; throws as [open] does. */
    suspend fun files(host: String, pairing: Pairing): FileLink = throw UnsupportedOperationException()

    /** The `/v3/nas` session with [pairing]; throws as [open] does. */
    suspend fun nas(host: String, pairing: Pairing): NasLink = throw UnsupportedOperationException()
}
