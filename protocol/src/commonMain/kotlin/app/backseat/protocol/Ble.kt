package app.backseat.protocol

import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * The Bluetooth LE link, version 2: the player is the GATT server (peripheral), a remote is the client
 * (central).
 *
 * The player advertises [BLE_SERVICE_UUID], connectable. The service holds three characteristics. None
 * of them, nor the notify descriptor, needs an encrypted link, so the system never asks to pair; a bond
 * left from version 1 is not used (whether it gets in the way has not been tried; the README asks to
 * remove it on both phones). Who may do what is settled by the messages below.
 *
 * - [BLE_INFO_UUID]: read. UTF-8 JSON [BleInfo], e.g.
 *   `{"link":2,"protocol":3,"pairing":false,"player":"00112233445566ff"}`. A remote reads it first: `link`
 *   must be [BLE_LINK_VERSION]; `player` is the player's id, by which a remote knows its own player among
 *   several; `pairing` says whether pairing mode is open (a code is shown on the player).
 * - [BLE_TO_PLAYER_UUID]: write with response. Fragments of the remote's messages.
 * - [BLE_FROM_PLAYER_UUID]: notify. Fragments of the player's messages.
 *
 * Messages are framed by [BleFraming]: one write or one notification is one fragment. A fragment is at
 * most ATT_MTU - 3 bytes (and never more than 512), header byte included; the player does not take
 * prepared (long) writes, so a remote must keep each write within that size (on iOS:
 * `maximumWriteValueLength(for: .withoutResponse)`, also for writes with response). While the player
 * holds a phone's connection, every write of it (to "to player", or to the notify descriptor) is answered
 * with success, whatever it held: the answer tells a remote nothing. A phone the player has let go (see
 * below), or never saw connect, is answered with an error (ATT "write not permitted") instead: its
 * connection is over for the player, so the remote must disconnect and connect again. The info is read
 * by anyone, always.
 *
 * A remote subscribes to "from player" first, and writes only once the subscription is confirmed: the
 * player sends nothing to a phone that has not subscribed, and drops what it writes before then.
 * Unsubscribing ends whatever ran on the connection (a pairing exchange, a handshake, a session); the
 * remote starts over when it subscribes again.
 *
 * The messages are those of the Wi-Fi link, from `app.backseat.protocol.secure`, told apart by their
 * first byte:
 *
 * - Pairing (types 0x01 to 0x08). A RemoteKey starts an exchange, and each message is answered as over
 *   `/v3/pair`. The player runs one exchange at a time over both links: a RemoteKey is answered with
 *   Failed (closed) while pairing mode is closed, and Failed (busy) while another exchange runs. A
 *   RemoteKey from a phone whose own exchange runs ends that one (it costs the code once the player has
 *   revealed) and starts anew. An exchange with no message for 5 s is over, and its next message is
 *   answered with Failed (closed). The connection stays when an exchange ends, whichever way: after
 *   PlayerClosing and RemoteClosing the remote goes on to the handshake on the same connection.
 * - The session handshake, on channel `ble`: Hello is answered with Welcome, or with NotPaired when the
 *   player does not know the remote (the connection stays, but the remote has to pair again). The next
 *   message after Welcome, whatever it is, is taken as Ready: one that does not open ends the connection.
 *   A handshake not finished 5 s after its Hello is forgotten, and a new Hello may start another. After
 *   5 NotPaired, unreadable Hellos or forgotten handshakes on one connection the player disconnects,
 *   without answering the last.
 * - A session: every message either way is sealed and has no type byte. The plain text is the UTF-8
 *   JSON of a [Request] (remote -> player) or a [Reply] (player -> remote). The player sends a
 *   [Reply.State] at once, then whenever the state changes, and at least every 2 s (a heartbeat).
 *   [Request.GetLibrary] is answered with one [Reply.Library]; [Request.GetThumb] with a [Reply.Thumb]
 *   without a picture (there are none over Bluetooth); a request that opens but is not a [Request]
 *   with [Reply.Error] `bad_message`. A message that does not open ends the connection, unanswered.
 *
 * Before a session, anything else a phone writes is ignored, and it is sent nothing but the answers
 * above: never a state, a reply or an error. A phone whose remote is removed from the player, or paired
 * again with a new key, is disconnected at once. Once the player has disconnected a phone, what it
 * still writes on that connection is dropped and answered with an error (the system may keep a
 * connection the player asked to end). At most 4 phones may be connected without a session: a
 * fifth makes the player disconnect the oldest idle one. A phone in a pairing exchange that still runs,
 * or waiting for its Ready after a Welcome, goes only when no idle one is left, so a remote that is
 * pairing or starting its session is not pushed out by others connecting.
 *
 * Limits: a message is at most [BLE_MAX_MESSAGE_BYTES], sealed. A reply that would be larger goes as
 * [Reply.Error] `too_large` instead. A larger message from a remote is dropped before a session, and
 * ends the connection in one (the two sides could no longer count the same messages).
 */

/** The GATT service the player offers and advertises. */
const val BLE_SERVICE_UUID = "83c7cd39-7479-4c3c-8ecb-6078dbac7b74"

/** Read: [BleInfo] as UTF-8 JSON. */
const val BLE_INFO_UUID = "83c7cd4a-7479-4c3c-8ecb-6078dbac7b74"

/** Write with response: fragments of the remote's messages. */
const val BLE_TO_PLAYER_UUID = "83c7cd4b-7479-4c3c-8ecb-6078dbac7b74"

/** Notify: fragments of the player's messages. */
const val BLE_FROM_PLAYER_UUID = "83c7cd4c-7479-4c3c-8ecb-6078dbac7b74"

/** The version of this link (characteristics, framing, messages). Separate from [PROTOCOL_VERSION]. */
const val BLE_LINK_VERSION = 2

/** The largest message either way, in bytes; in a session, as sealed. */
const val BLE_MAX_MESSAGE_BYTES = 128 * 1024

/** The info characteristic's value. */
@Serializable
data class BleInfo(
    @Required val link: Int = BLE_LINK_VERSION,
    @Required val protocol: Int = PROTOCOL_VERSION,
    /** Pairing mode is open: the player shows a code, and takes a new remote. */
    val pairing: Boolean,
    /** The player's id: 16 lowercase hex characters. */
    val player: String,
)

/** Encodes and decodes the info characteristic's JSON as UTF-8 bytes. Decoding never throws: bad input is null. */
object BleCodec {
    // The same settings as [Codec].
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(info: BleInfo): ByteArray = json.encodeToString(BleInfo.serializer(), info).encodeToByteArray()

    fun decodeInfo(bytes: ByteArray): BleInfo? =
        try {
            json.decodeFromString(BleInfo.serializer(), bytes.decodeToString())
        } catch (_: IllegalArgumentException) {
            // Bad JSON is a SerializationException, a kind of IllegalArgumentException. Invalid UTF-8 does
            // not throw in decodeToString; it becomes U+FFFD, which is bad JSON.
            null
        }
}
