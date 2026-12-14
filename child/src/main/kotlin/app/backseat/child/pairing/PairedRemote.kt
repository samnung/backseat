package app.backseat.child.pairing

import app.backseat.protocol.secure.PairingWire
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull

/** A remote paired with a code: it may control the player, over Wi-Fi or Bluetooth, with [key]. */
class PairedRemote(
    /** The id the player gave it while pairing: 16 lowercase hex characters. */
    val id: String,
    /** What the remote called itself ("iPhone", "Android phone"). */
    val name: String,
    /** When it was added, in ms since the epoch. */
    val addedAtMs: Long,
    /** The pairing key its sessions start from. */
    val key: ByteArray,
)

/** The paired remotes as one string, for the store. Reading never throws: anything unreadable is left out. */
object PairedRemotes {
    fun encode(remotes: List<PairedRemote>): String = buildJsonArray {
        remotes.forEach { remote ->
            add(
                buildJsonObject {
                    put(ID, JsonPrimitive(remote.id))
                    put(NAME, JsonPrimitive(remote.name))
                    put(ADDED_AT, JsonPrimitive(remote.addedAtMs))
                    put(KEY, JsonPrimitive(hex(remote.key)))
                },
            )
        }
    }.toString()

    fun decode(text: String?): List<PairedRemote> {
        if (text.isNullOrEmpty()) return emptyList()
        val array = try {
            Json.parseToJsonElement(text) as? JsonArray
        } catch (_: IllegalArgumentException) {
            null
        } ?: return emptyList()
        return array.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val id = o.string(ID)?.takeIf(PairingWire::isId) ?: return@mapNotNull null
            val name = o.string(NAME) ?: return@mapNotNull null
            val addedAt = (o[ADDED_AT] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val key = o.string(KEY)?.let(::unhex)?.takeIf { it.size == KEY_BYTES } ?: return@mapNotNull null
            PairedRemote(id, name, addedAt, key)
        }.distinctBy { it.id }
    }

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private fun unhex(text: String): ByteArray? {
        if (text.length % 2 != 0) return null
        return ByteArray(text.length / 2) { i ->
            val high = Character.digit(text[2 * i], 16)
            val low = Character.digit(text[2 * i + 1], 16)
            if (high < 0 || low < 0) return null
            (high * 16 + low).toByte()
        }
    }

    private const val ID = "id"
    private const val NAME = "name"
    private const val ADDED_AT = "addedAtMs"
    private const val KEY = "key"
    private const val KEY_BYTES = 32
}
