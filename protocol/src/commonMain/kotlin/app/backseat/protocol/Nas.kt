package app.backseat.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * `/v3/nas`: a remote choosing which shows the player fetches from the NAS at home. The remote asks, the player
 * answers every request with exactly one reply. The player does the fetching by itself, with no remote around.
 */

/** Something that shares files on the player's network. */
@Serializable
data class NasPlace(val name: String, val address: String)

/** One show: a folder in the folder with the shows, with everything inside it. */
@Serializable
data class NasShow(
    val name: String,
    /** Null until the player has looked inside. */
    val videos: Int? = null,
    val bytes: Long = 0,
    /** What the player does not have of it yet. */
    val leftBytes: Long = 0,
    /** How many of its videos the player has. */
    val have: Int = 0,
    val wanted: Boolean = false,
)

/** Why a NAS cannot be used. */
@Serializable
enum class NasProblem {
    /** Nothing answers at that address. */
    NotFound,

    /** The user name or the password is wrong, or this user may not read there. */
    Refused,

    /** There is no such shared folder, or the folder with the shows is gone. */
    NoFolder,

    /** Another NAS than the one signed in to answers there. The sign-in was not sent to it. */
    Another,

    /** Anything else; it is tried again. */
    Trouble,
}

/** Why nothing is being fetched now, although something is wanted. */
@Serializable
enum class NasWait {
    /** A video plays, the child sleeps, or the camera or the sound is on. */
    Busy,
    Battery,

    /** Not on a Wi-Fi network that costs nothing. */
    NoWifi,

    /** A remote is copying a video to the player. */
    Remote,
}

@Serializable
data class NasStatus(
    /** The address signed in to; null when there is none. */
    val address: String? = null,
    val share: String = "",
    /** The folder with the shows, below the shared one; null until it is chosen. */
    val root: String? = null,
    val shows: List<NasShow> = emptyList(),
    /** What the player still has room for, once the space that always stays free is taken off. */
    val roomBytes: Long = 0,
    /** The show being fetched now. */
    val fetching: String? = null,
    /** The name of the video being fetched. */
    val file: String? = null,
    /** How much of that video is here. Stays while the fetching waits, so that the whole does not shrink. */
    val fetchedBytes: Long = 0,
    val fetchingBytes: Long = 0,
    val wait: NasWait? = null,
    val problem: NasProblem? = null,
    /** So many bytes more are needed for the next video. */
    val missingBytes: Long = 0,
    /** The player is finding out what the NAS has. */
    val looking: Boolean = false,
)

@Serializable
sealed interface NasRequest {
    @Serializable @SerialName("Status") data object Status : NasRequest

    /** What shares files on this network; takes some seconds. */
    @Serializable @SerialName("Find") data object Find : NasRequest

    /** Answered with the status, or the problem. Nothing is kept unless it worked. Without a password: as a guest. */
    @Serializable @SerialName("SignIn")
    data class SignIn(val address: String, val share: String, val user: String, val password: String) : NasRequest {
        override fun toString() = "SignIn" // never the password in a log
    }

    /** The folders inside [path], below the shared folder; empty for that one itself. */
    @Serializable @SerialName("Folders") data class Folders(val path: String) : NasRequest

    /** The shows are in [path]. */
    @Serializable @SerialName("Use") data class Use(val path: String) : NasRequest

    @Serializable @SerialName("Want") data class Want(val show: String, val wanted: Boolean) : NasRequest

    /** Forgets the sign-in and all that was wanted. No video is deleted. */
    @Serializable @SerialName("Forget") data object Forget : NasRequest
}

@Serializable
sealed interface NasReply {
    @Serializable @SerialName("Now") data class Now(val status: NasStatus) : NasReply
    @Serializable @SerialName("Places") data class Places(val places: List<NasPlace>) : NasReply
    @Serializable @SerialName("Inside") data class Inside(val folders: List<String>) : NasReply
    @Serializable @SerialName("Failed") data class Failed(val problem: NasProblem) : NasReply
}

object NasCodec {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    fun encode(request: NasRequest): ByteArray = json.encodeToString(NasRequest.serializer(), request).encodeToByteArray()
    fun encode(reply: NasReply): ByteArray = json.encodeToString(NasReply.serializer(), reply).encodeToByteArray()

    fun decodeRequest(bytes: ByteArray): NasRequest? = tried { json.decodeFromString(NasRequest.serializer(), bytes.decodeToString()) }
    fun decodeReply(bytes: ByteArray): NasReply? = tried { json.decodeFromString(NasReply.serializer(), bytes.decodeToString()) }

    // The message of the exception holds the text it could not read, so it goes nowhere.
    private inline fun <T> tried(decode: () -> T): T? = try {
        decode()
    } catch (_: IllegalArgumentException) {
        null
    }
}
