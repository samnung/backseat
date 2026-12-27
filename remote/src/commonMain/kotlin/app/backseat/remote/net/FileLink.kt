package app.backseat.remote.net

import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.FILE_REQUESTS_AHEAD
import app.backseat.protocol.FileCodec
import app.backseat.protocol.FileEntry
import app.backseat.protocol.FileReply
import app.backseat.protocol.FileRequest
import app.backseat.protocol.secure.SecureSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One `/v3/files` session: the player's videos as files. Used by one coroutine, one call at a time. Any
 * call throws [FileLinkException] when the connection ended, the player stayed silent, or the video is
 * gone; after that, or after a collector of [pieces] was cancelled, only [close] is left to call.
 */
interface FileLink {
    suspend fun list(): List<FileEntry>

    /** The bytes of video [id] from byte [from] to the end, in order. */
    fun pieces(id: String, from: Long): Flow<ByteArray>

    /** The SHA-256 of the whole video, lowercase hex. */
    suspend fun sum(id: String): String

    fun close()
}

class FileLinkException(message: String) : Exception(message)

internal class SealedFileLink(private val pipe: MessagePipe, private val session: SecureSession) : FileLink {

    override suspend fun list(): List<FileEntry> {
        ask(FileRequest.List)
        return (answer(LIST_TIMEOUT_MS) as? FileReply.Listing ?: wrong()).files
    }

    /** Asks ahead, so the next piece is on its way while this one is being written. */
    override fun pieces(id: String, from: Long): Flow<ByteArray> = flow {
        var next = from
        var open = 0
        var ended = false
        while (true) {
            while (!ended && open < FILE_REQUESTS_AHEAD) {
                ask(FileRequest.Piece(id, next))
                next += FILE_PIECE_BYTES
                open++
            }
            if (open == 0) break
            val piece = answer(PIECE_TIMEOUT_MS) as? FileReply.Piece ?: wrong()
            open--
            if (ended) continue // asked for before the end was known: empty
            if (piece.bytes.size < FILE_PIECE_BYTES) ended = true
            if (piece.bytes.isNotEmpty()) emit(piece.bytes)
        }
    }

    override suspend fun sum(id: String): String {
        ask(FileRequest.Sum(id))
        return (answer(SUM_TIMEOUT_MS) as? FileReply.Sum ?: wrong()).sha256
    }

    private suspend fun ask(request: FileRequest) {
        if (!pipe.send(session.seal(FileCodec.encode(request)))) throw FileLinkException("the connection ended")
    }

    private suspend fun answer(timeoutMs: Long): FileReply {
        val received = withTimeoutOrNull(timeoutMs) { pipe.incoming.receiveCatching() } ?: throw FileLinkException("no answer")
        val sealed = received.getOrNull() ?: throw FileLinkException("the connection ended")
        val plain = session.open(sealed) ?: throw FileLinkException("a message did not open")
        return FileCodec.decodeReply(plain) ?: wrong()
    }

    private fun wrong(): Nothing = throw FileLinkException("the video is gone, or the answer is another one")

    override fun close() = pipe.close()

    private companion object {
        const val PIECE_TIMEOUT_MS = 10_000L

        /** The first listing reads a little of every video. */
        const val LIST_TIMEOUT_MS = 60_000L

        /** The player reads the whole film for it. */
        const val SUM_TIMEOUT_MS = 180_000L
    }
}
