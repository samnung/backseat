package app.backseat.protocol

import kotlin.io.encoding.Base64
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Version 3: one request/reply message set, the same over Wi-Fi (`/v3/control`) and Bluetooth.
 * The JSON "type" is the serial name of each case.
 */

/** Remote -> player. */
@Serializable
sealed interface Request {
    /** A command. */
    @Serializable @SerialName("Cmd") data class Cmd(val command: Command) : Request

    /** Asks for the library; answered with one [Reply.Library]. */
    @Serializable @SerialName("GetLibrary") data object GetLibrary : Request

    /** Asks for the thumbnail of a video; answered with one [Reply.Thumb]. */
    @Serializable @SerialName("GetThumb") data class GetThumb(val videoId: String) : Request
}

/** Player -> remote. */
@Serializable
sealed interface Reply {
    @Serializable @SerialName("State") data class State(val state: PlayerState) : Reply

    @Serializable @SerialName("Library") data class Library(val library: LibraryResponse) : Reply

    /** [jpeg] is the picture as standard Base64 with padding; null means the video has none. */
    @Serializable @SerialName("Thumb") data class Thumb(val videoId: String, val jpeg: String?) : Reply

    /** [code] is one of the constants below. */
    @Serializable @SerialName("Error") data class Error(val code: String) : Reply {
        companion object {
            /** A complete message that is not a [Request]. */
            const val BAD_MESSAGE = "bad_message"

            /** A message over the size limit. */
            const val TOO_LARGE = "too_large"
        }
    }
}

/** The picture's bytes, or null when there is none or the text is not valid Base64. Never throws. */
fun Reply.Thumb.bytes(): ByteArray? {
    val text = jpeg ?: return null
    return try {
        Base64.Default.decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }
}

fun thumbReply(videoId: String, jpeg: ByteArray?): Reply.Thumb =
    Reply.Thumb(videoId, jpeg?.let { Base64.Default.encode(it) })

/** The body of `/v3/ping`. */
@Serializable
data class PingInfo(
    @Required val protocol: Int = PROTOCOL_VERSION,
    /** The player's id: 16 lowercase hex characters. */
    val player: String,
    /** The player accepts a new remote right now. */
    val pairing: Boolean,
)
