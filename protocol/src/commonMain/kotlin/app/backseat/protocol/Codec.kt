package app.backseat.protocol

import kotlinx.serialization.json.Json

object Codec {
    private val json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(c: Command): String = json.encodeToString(Command.serializer(), c)
    fun encode(m: ServerMessage): String = json.encodeToString(ServerMessage.serializer(), m)
    fun encode(l: LibraryResponse): String = json.encodeToString(LibraryResponse.serializer(), l)

    fun decodeCommand(s: String): Command? =
        decode { json.decodeFromString(Command.serializer(), s) }

    fun decodeServerMessage(s: String): ServerMessage? =
        decode { json.decodeFromString(ServerMessage.serializer(), s) }

    fun decodeLibrary(s: String): LibraryResponse? =
        decode { json.decodeFromString(LibraryResponse.serializer(), s) }

    // Malformed input must never throw: serialization failures surface as
    // SerializationException or IllegalArgumentException.
    private inline fun <T> decode(block: () -> T): T? =
        try {
            block()
        } catch (_: IllegalArgumentException) {
            null
        }
}
