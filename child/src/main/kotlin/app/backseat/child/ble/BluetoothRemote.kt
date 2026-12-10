package app.backseat.child.ble

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** A remote a parent added: it may control the player over Bluetooth while bonded. */
data class BluetoothRemote(
    /** Its Bluetooth address, as Android reports it for the connection. */
    val address: String,
    /** Its Bluetooth name when it was added, if Android knew it. */
    val name: String?,
    /** When it was added, in ms since the epoch. */
    val addedAtMs: Long,
)

/** The allow-list as one string, for the store. Reading never throws: anything unreadable is left out. */
object BluetoothRemotes {
    fun encode(remotes: List<BluetoothRemote>): String = buildJsonArray {
        remotes.forEach { remote ->
            add(
                buildJsonObject {
                    put(ADDRESS, JsonPrimitive(remote.address))
                    put(NAME, remote.name?.let(::JsonPrimitive) ?: JsonNull)
                    put(ADDED_AT, JsonPrimitive(remote.addedAtMs))
                },
            )
        }
    }.toString()

    fun decode(text: String?): List<BluetoothRemote> {
        if (text.isNullOrEmpty()) return emptyList()
        val array = try {
            Json.parseToJsonElement(text) as? JsonArray
        } catch (_: IllegalArgumentException) {
            null
        } ?: return emptyList()
        return array.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val address = (o[ADDRESS] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
            val addedAt = (o[ADDED_AT] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val name = (o[NAME] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            BluetoothRemote(address, name, addedAt)
        }.distinctBy { it.address }
    }

    private const val ADDRESS = "address"
    private const val NAME = "name"
    private const val ADDED_AT = "addedAtMs"
}
