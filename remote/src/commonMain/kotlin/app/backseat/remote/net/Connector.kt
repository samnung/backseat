package app.backseat.remote.net

import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.Reply
import kotlinx.coroutines.flow.Flow

/**
 * One open socket to the Android. [messages] is collected once; it completes when the socket
 * closes for any reason, and cancelling the collector closes the socket.
 */
interface Link {
    /** The player's states and errors; answers to [library] and [thumb] are not among them. */
    val messages: Flow<Reply>

    /** Does nothing when the socket is closed. */
    suspend fun send(command: Command)

    /** The library, asked for on this link; null when it cannot be had. */
    suspend fun library(): LibraryResponse?

    /** The picture of [videoId], asked for on this link; null when there is none or it cannot be had. */
    suspend fun thumb(videoId: String): ByteArray?
}

interface Connector {
    /** True only when [host] answers like the player does; never throws. */
    suspend fun ping(host: String, timeoutMs: Long): Boolean

    /** Throws when the socket cannot be opened. */
    suspend fun open(host: String): Link

    suspend fun library(host: String): LibraryResponse?
    suspend fun thumb(host: String, videoId: String): ByteArray?

    /**
     * The `/camera` socket: one JPEG per item, as they come. Collecting opens the socket and throws
     * when it cannot be opened; the flow completes when the socket closes, and cancelling the collector
     * closes it.
     */
    fun camera(host: String): Flow<ByteArray>
}
