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

    fun encode(r: Request): ByteArray = json.encodeToString(Request.serializer(), r).encodeToByteArray()
    fun encode(r: Reply): ByteArray = json.encodeToString(Reply.serializer(), r).encodeToByteArray()
    fun encode(p: PingInfo): String = json.encodeToString(PingInfo.serializer(), p)

    fun decodeCommand(s: String): Command? =
        decode { json.decodeFromString(Command.serializer(), s) }

    fun decodeServerMessage(s: String): ServerMessage? =
        decode { json.decodeFromString(ServerMessage.serializer(), s) }

    fun decodeLibrary(s: String): LibraryResponse? =
        decode { json.decodeFromString(LibraryResponse.serializer(), s) }

    fun decodeRequest(bytes: ByteArray): Request? =
        decode { json.decodeFromString(Request.serializer(), bytes.decodeToString()) }

    fun decodeReply(bytes: ByteArray): Reply? =
        decode { json.decodeFromString(Reply.serializer(), bytes.decodeToString()) }

    fun decodePing(s: String): PingInfo? =
        decode { json.decodeFromString(PingInfo.serializer(), s) }

    // Malformed input must never throw: serialization failures surface as
    // SerializationException or IllegalArgumentException. Invalid UTF-8 becomes U+FFFD, which fails as JSON.
    private inline fun <T> decode(block: () -> T): T? =
        try {
            block()
        } catch (_: IllegalArgumentException) {
            null
        }
}
