package app.backseat.protocol

import app.backseat.protocol.secure.SystemCrypto
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * `/v3/files`: a remote copying the player's videos. The remote asks, the player answers every request
 * with exactly one reply, in order, so the remote may ask ahead ([FILE_REQUESTS_AHEAD]) and neither side
 * ever holds more than that in memory. The player decides nothing: what to copy, when, and from where in
 * the file to go on is the remote's business.
 */

/** The most bytes of a video in one reply; a shorter piece is the last one. */
const val FILE_PIECE_BYTES = 256 * 1024

/** How many requests a remote keeps open at once: enough that the next piece is always on its way. */
const val FILE_REQUESTS_AHEAD = 4

/** The largest message on this socket, before sealing: a listing of some ten thousand videos. */
const val FILE_MAX_MESSAGE_BYTES = 4 * 1024 * 1024

/** One video file on the player. [folder] is its section: the path under `Movies`, empty for `Movies` itself. */
@Serializable
data class FileEntry(
    /** The video's id in the library. */
    val id: String,
    /** What is in the file ([videoMark]); the same on every phone, whatever the file is called. */
    val mark: String,
    val folder: String,
    val name: String,
    val bytes: Long,
)

@Serializable
sealed interface FileRequest {
    @Serializable @SerialName("List") data object List : FileRequest

    /** The next [FILE_PIECE_BYTES] of video [id], starting at byte [from]. */
    @Serializable @SerialName("Piece") data class Piece(val id: String, val from: Long) : FileRequest

    /** The SHA-256 of all of video [id]; takes the player a while. */
    @Serializable @SerialName("Sum") data class Sum(val id: String) : FileRequest
}

sealed interface FileReply {
    data class Listing(val files: List<FileEntry>) : FileReply

    /** Empty when the file ends before the byte asked for. */
    class Piece(val bytes: ByteArray) : FileReply

    /** Lowercase hex. */
    data class Sum(val sha256: String) : FileReply

    /** There is no such video (any more), or it cannot be read. */
    data object Gone : FileReply
}

/** Requests are JSON; a reply starts with one byte that says whether JSON or the bytes of a video follow. */
object FileCodec {
    private const val JSON: Byte = 1
    private const val PIECE: Byte = 2

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Told(val files: List<FileEntry>? = null, val sha256: String? = null)

    fun encode(request: FileRequest): ByteArray = json.encodeToString(FileRequest.serializer(), request).encodeToByteArray()

    fun decodeRequest(bytes: ByteArray): FileRequest? = try {
        json.decodeFromString(FileRequest.serializer(), bytes.decodeToString())
    } catch (_: IllegalArgumentException) {
        null
    }

    fun encode(reply: FileReply): ByteArray = when (reply) {
        is FileReply.Piece -> byteArrayOf(PIECE) + reply.bytes
        is FileReply.Listing -> told(Told(files = reply.files))
        is FileReply.Sum -> told(Told(sha256 = reply.sha256))
        FileReply.Gone -> told(Told())
    }

    private fun told(what: Told) = byteArrayOf(JSON) + json.encodeToString(Told.serializer(), what).encodeToByteArray()

    fun decodeReply(bytes: ByteArray): FileReply? = when (bytes.firstOrNull()) {
        PIECE -> FileReply.Piece(bytes.copyOfRange(1, bytes.size))
        JSON -> try {
            val told = json.decodeFromString(Told.serializer(), bytes.decodeToString(startIndex = 1))
            when {
                told.files != null -> FileReply.Listing(told.files)
                told.sha256 != null -> FileReply.Sum(told.sha256)
                else -> FileReply.Gone
            }
        } catch (_: IllegalArgumentException) {
            null
        }
        else -> null
    }
}

/** How much of each end of a file goes into its [videoMark]. */
const val MARK_END_BYTES = 1024 * 1024

/**
 * Tells videos apart by what is in them: the size, and the first and the last [MARK_END_BYTES] (the whole
 * file twice when it is smaller). Quick to work out even for a film, and the same on both phones.
 */
fun videoMark(bytes: Long, head: ByteArray, tail: ByteArray): String {
    val size = ByteArray(8) { (bytes ushr (56 - 8 * it)).toByte() }
    return SystemCrypto.sha256(size + head + tail).toHexString()
}

/** A folder and a file name another phone sent, safe to use as a path below a folder of one's own. */
fun isSafeVideoPath(folder: String, name: String): Boolean =
    isSafeSegment(name) && (folder.isEmpty() || folder.split('/').all(::isSafeSegment))

private fun isSafeSegment(segment: String): Boolean =
    segment.isNotBlank() && !segment.startsWith('.') && segment.none { it == '/' || it == '\\' || it.code < 32 } &&
        segment.encodeToByteArray().size <= 240
