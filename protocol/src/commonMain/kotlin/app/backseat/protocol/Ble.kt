package app.backseat.protocol

import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The Bluetooth LE link: the player is the GATT server (peripheral), a remote is the client (central).
 *
 * The player advertises [BLE_SERVICE_UUID], connectable. The service holds three characteristics:
 *
 * - [BLE_INFO_UUID]: read, no encryption needed. UTF-8 JSON [BleInfo], e.g.
 *   `{"link":2,"protocol":3,"pairing":false,"player":"00112233445566ff"}`. A remote reads it first: `link` must be [BLE_LINK_VERSION];
 *   `pairing` says whether the player accepts a new remote right now.
 * - [BLE_TO_PLAYER_UUID]: write with response, encrypted link required. Fragments of [BleRequest] messages.
 * - [BLE_FROM_PLAYER_UUID]: notify, encrypted link required (its client configuration descriptor too).
 *   Fragments of [BleReply] messages.
 *
 * Messages are UTF-8 JSON, framed by [BleFraming]: one write or one notification is one fragment.
 * A fragment is at most ATT_MTU - 3 bytes (and never more than 512), header byte included; the player
 * does not take prepared (long) writes, so a remote must keep each write within that size (on iOS:
 * `maximumWriteValueLength(for: .withoutResponse)`, also for writes with response).
 *
 * Because the data characteristics need an encrypted link, the first write or subscription of a phone
 * that is not bonded makes the system's pairing prompt appear on both phones. Being bonded is not
 * enough: the player also keeps a list of the remotes a parent added. A write from a phone that is not
 * on it is answered with ATT error 0x08 (Insufficient Authorization), and the phone is sent nothing.
 *
 * After subscribing, a remote is sent a [BleReply.State] at once, then whenever the state changes, and
 * at least every 2 s (a heartbeat). [BleRequest.GetLibrary] is answered with one [BleReply.Library].
 */

/** The GATT service the player offers and advertises. */
const val BLE_SERVICE_UUID = "83c7cd39-7479-4c3c-8ecb-6078dbac7b74"

/** Read: [BleInfo] as UTF-8 JSON. No encryption needed. */
const val BLE_INFO_UUID = "83c7cd4a-7479-4c3c-8ecb-6078dbac7b74"

/** Write with response: fragments of [BleRequest]s. Encrypted link required. */
const val BLE_TO_PLAYER_UUID = "83c7cd4b-7479-4c3c-8ecb-6078dbac7b74"

/** Notify: fragments of [BleReply]s. Encrypted link required, for its client configuration descriptor too. */
const val BLE_FROM_PLAYER_UUID = "83c7cd4c-7479-4c3c-8ecb-6078dbac7b74"

/** The version of this link (characteristics, framing, messages). Separate from [PROTOCOL_VERSION]. */
const val BLE_LINK_VERSION = 2

/** The largest message, in bytes of UTF-8 JSON, either way. A larger one is dropped by its receiver. */
const val BLE_MAX_MESSAGE_BYTES = 128 * 1024

/** The info characteristic's value. */
@Serializable
data class BleInfo(
    @Required val link: Int = BLE_LINK_VERSION,
    @Required val protocol: Int = PROTOCOL_VERSION,
    /** The player accepts a new remote right now: a parent opened "Add a Bluetooth remote". */
    val pairing: Boolean,
    /** The player's id: 16 lowercase hex characters. */
    val player: String,
)

/** Remote -> player. The JSON "type" is the simple name of each case. */
@Serializable
sealed interface BleRequest {
    /** A command, exactly as over Wi-Fi. */
    @Serializable @SerialName("Cmd") data class Cmd(val command: Command) : BleRequest

    /** Asks for the library; answered with one [BleReply.Library]. */
    @Serializable @SerialName("GetLibrary") data object GetLibrary : BleRequest
}

/** Player -> remote. The JSON "type" is the simple name of each case. */
@Serializable
sealed interface BleReply {
    @Serializable @SerialName("State") data class State(val state: PlayerState) : BleReply

    @Serializable @SerialName("Library") data class Library(val library: LibraryResponse) : BleReply

    /** [code] is one of the constants below. */
    @Serializable @SerialName("Error") data class Error(val code: String) : BleReply {
        companion object {
            /** A complete message that is not a [BleRequest]. */
            const val BAD_MESSAGE = "bad_message"

            /** A message over [BLE_MAX_MESSAGE_BYTES]: a request the player dropped, or a reply it could not send. */
            const val TOO_LARGE = "too_large"

            /** The last message before the player disconnects a remote a parent has just removed from its list. */
            const val NOT_PAIRED = "not_paired"
        }
    }
}

/** Encodes and decodes the link's JSON, as UTF-8 bytes. Decoding never throws: malformed input is null. */
object BleCodec {
    // The same settings as [Codec].
    private val json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(info: BleInfo): ByteArray = json.encodeToString(BleInfo.serializer(), info).encodeToByteArray()
    fun encode(request: BleRequest): ByteArray = json.encodeToString(BleRequest.serializer(), request).encodeToByteArray()
    fun encode(reply: BleReply): ByteArray = json.encodeToString(BleReply.serializer(), reply).encodeToByteArray()

    fun decodeInfo(bytes: ByteArray): BleInfo? = decode { json.decodeFromString(BleInfo.serializer(), bytes.decodeToString()) }
    fun decodeRequest(bytes: ByteArray): BleRequest? = decode { json.decodeFromString(BleRequest.serializer(), bytes.decodeToString()) }
    fun decodeReply(bytes: ByteArray): BleReply? = decode { json.decodeFromString(BleReply.serializer(), bytes.decodeToString()) }

    // Invalid UTF-8 becomes U+FFFD (decodeToString does not throw), which then fails as JSON.
    // Serialization failures surface as SerializationException or IllegalArgumentException.
    private inline fun <T> decode(block: () -> T): T? =
        try {
            block()
        } catch (_: IllegalArgumentException) {
            null
        }
}
