package app.backseat.remote.net

import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.FILE_PUTS_AHEAD
import app.backseat.protocol.FILE_PUT_BYTES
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
 * One `/v3/files` session: videos from the player and to it. Used by one coroutine, one call at a time. Any
 * call throws [FileLinkException] when the connection ended, the player stayed silent, or the video is
 * gone; after that, or after a collector of [pieces] was cancelled, only [close] is left to call.
 */
interface FileLink {
    suspend fun list(): List<FileEntry>

    /** The bytes of video [id] from byte [from] to the end, in order. */
    fun pieces(id: String, from: Long): Flow<ByteArray>

    /** The SHA-256 of the whole video, lowercase hex. */
    suspend fun sum(id: String): String

    /**
     * Sends [video] to the player: what it does not have yet of it, taken from [read] (up to that many bytes
     * from a byte on), then [sha256] of all of it,
     * worked out only when it is needed. [onSent] hears how much the player has.
     */
    suspend fun send(video: FileEntry, sha256: suspend () -> String, read: suspend (from: Long, max: Int) -> ByteArray, onSent: (Long) -> Unit): Sent

    fun close()
}

sealed interface Sent {
    /** The player has the whole video, and shows it. */
    data object Kept : Sent

    /** It arrived changed, and is gone again. */
    data object Wrong : Sent

    data class Full(val missing: Long) : Sent

    /** The player does not take this one: its name is not a video's, or another remote is sending. */
    data object Refused : Sent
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

    override suspend fun send(video: FileEntry, sha256: suspend () -> String, read: suspend (Long, Int) -> ByteArray, onSent: (Long) -> Unit): Sent {
        ask(FileRequest.Begin(video.mark, video.folder, video.name, video.bytes))
        val have = when (val answer = answer(BEGIN_TIMEOUT_MS)) {
            is FileReply.Have -> answer.bytes
            is FileReply.Full -> return Sent.Full(answer.missing)
            FileReply.Gone -> return Sent.Refused
            else -> wrong()
        }
        onSent(have)
        var next = have
        var taken = have
        val open = ArrayDeque<Int>()
        while (true) {
            while (next < video.bytes && open.size < FILE_PUTS_AHEAD) {
                val bytes = read(next, FILE_PUT_BYTES)
                if (bytes.isEmpty()) throw FileLinkException("the video became shorter")
                ask(FileRequest.Put(bytes))
                next += bytes.size
                open += bytes.size
            }
            if (open.isEmpty()) break
            if (answer(PIECE_TIMEOUT_MS) != FileReply.Taken) wrong()
            taken += open.removeFirst()
            onSent(taken)
        }
        ask(FileRequest.End(sha256()))
        val kept = answer(SUM_TIMEOUT_MS) as? FileReply.Kept ?: wrong()
        return if (kept.right) Sent.Kept else Sent.Wrong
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

        /** The player first lets another socket finish, for a while. */
        const val BEGIN_TIMEOUT_MS = 10_000L

        /** The first listing reads a little of every video. */
        const val LIST_TIMEOUT_MS = 60_000L

        /** The player reads the whole film for it. */
        const val SUM_TIMEOUT_MS = 180_000L
    }
}
