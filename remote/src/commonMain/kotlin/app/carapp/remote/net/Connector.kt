package app.carapp.remote.net

import app.carapp.protocol.Command
import app.carapp.protocol.LibraryResponse
import app.carapp.protocol.ServerMessage
import kotlinx.coroutines.flow.Flow

/**
 * One open socket to the Android. [messages] is collected once; it completes when the socket
 * closes for any reason, and cancelling the collector closes the socket.
 */
interface Link {
    val messages: Flow<ServerMessage>

    /** Does nothing when the socket is closed. */
    suspend fun send(command: Command)
}

interface Connector {
    /** True only when [host] answers like the player does; never throws. */
    suspend fun ping(host: String, timeoutMs: Long): Boolean

    /** Throws when the socket cannot be opened. */
    suspend fun open(host: String): Link

    suspend fun library(host: String): LibraryResponse?
    suspend fun thumb(host: String, videoId: String): ByteArray?

    /** Implemented in a later task. */
    fun camera(host: String): Flow<ByteArray>
}
