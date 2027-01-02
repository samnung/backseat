package app.backseat.child.server

import app.backseat.child.library.InboxTurn
import app.backseat.child.library.IncomingVideo
import app.backseat.child.library.OpenVideo
import app.backseat.child.library.VideoFiles
import app.backseat.child.library.VideoInbox
import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.FileReply
import app.backseat.protocol.FileRequest
import app.backseat.protocol.KEEP_FREE_BYTES
import app.backseat.protocol.isSafeVideoPath
import app.backseat.protocol.isVideoMark
import app.backseat.protocol.secure.SystemCrypto
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Answers one `/v3/files` socket, request by request, on a thread that may block. The file asked for last
 * stays open between its pieces, and so does the video coming in. Only one socket at a time brings one
 * in ([inboxTurn], shared by all): the same half-finished file must not be written twice at once, as when
 * a remote comes back while its old socket is still ending. [close] whenever the socket ends.
 */
internal class FileDesk(
    private val files: VideoFiles,
    private val inbox: VideoInbox?,
    private val inboxTurn: InboxTurn,
    private val turnTimeout: Duration = 5.seconds,
    private val log: (String) -> Unit = {},
) : Closeable {
    private var outId: String? = null
    private var out: OpenVideo? = null

    private class Coming(val video: IncomingVideo, val bytes: Long)

    private var coming: Coming? = null
    private var hasTurn = false

    suspend fun answer(request: FileRequest): FileReply = try {
        when (request) {
            FileRequest.List -> FileReply.Listing(files.entries())
            is FileRequest.Piece -> if (request.from < 0) null else fileOf(request.id)?.let { FileReply.Piece(it.read(request.from, FILE_PIECE_BYTES)) }
            is FileRequest.Sum -> fileOf(request.id)?.let { FileReply.Sum(sumOf(it)) }
            is FileRequest.Begin -> begin(request)
            is FileRequest.Put -> put(request.bytes)
            is FileRequest.End -> end(request.sha256)
        } ?: FileReply.Gone
    } catch (e: IOException) {
        log("files: ${request::class.java.simpleName} ended on ${e::class.java.name}")
        closeOut() // a file that went away is looked for afresh
        closeComing()
        FileReply.Gone
    }

    private suspend fun fileOf(id: String): OpenVideo? {
        if (outId != id) {
            closeOut()
            out = files.open(id)
            outId = id
        }
        return out
    }

    private suspend fun begin(request: FileRequest.Begin): FileReply? {
        closeComing()
        val inbox = inbox ?: return null
        if (!isVideoMark(request.mark) || !isSafeVideoPath(request.folder, request.name) || request.bytes <= 0) return null
        withTimeoutOrNull(turnTimeout) {
            inboxTurn.lock()
            hasTurn = true
        }
        if (!hasTurn) return null
        var video = inbox.open(request.mark, request.folder, request.name)
        if (video != null && video.have > request.bytes) { // more than all of it: not this video
            video.discard()
            video.close()
            video = inbox.open(request.mark, request.folder, request.name)
        }
        if (video == null) {
            closeComing()
            return null
        }
        coming = Coming(video, request.bytes)
        val short = KEEP_FREE_BYTES + request.bytes - video.have - inbox.freeBytes()
        if (short > 0) {
            closeComing() // what is here of it stays, for when there is room
            return FileReply.Full(short)
        }
        return FileReply.Have(video.have)
    }

    private fun put(bytes: ByteArray): FileReply? {
        val coming = coming ?: return null
        if (coming.video.have + bytes.size > coming.bytes) {
            closeComing()
            return null
        }
        coming.video.add(bytes)
        return FileReply.Taken
    }

    private suspend fun end(sha256: String): FileReply? {
        val coming = coming ?: return null
        val right = coming.video.have == coming.bytes && sumOf(coming.video) == sha256
        if (right) coming.video.keep() else coming.video.discard()
        closeComing()
        return FileReply.Kept(right)
    }

    private suspend fun sumOf(file: OpenVideo): String {
        val sum = SystemCrypto.sha256()
        var at = 0L
        while (true) {
            currentCoroutineContext().ensureActive() // the remote may be gone long before the end of a film
            val bytes = file.read(at, SUM_READ_BYTES)
            if (bytes.isEmpty()) return sum.digest().toHexString()
            sum.add(bytes)
            at += bytes.size
        }
    }

    private fun closeOut() {
        outId = null
        val file = out
        out = null
        file?.closeQuietly()
    }

    private fun closeComing() {
        val video = coming?.video
        coming = null
        video?.closeQuietly()
        if (hasTurn) {
            hasTurn = false
            inboxTurn.unlock()
        }
    }

    private fun Closeable.closeQuietly() = try {
        close()
    } catch (_: IOException) {
    }

    override fun close() {
        closeOut()
        closeComing()
    }

    private companion object {
        const val SUM_READ_BYTES = 1024 * 1024
    }
}
