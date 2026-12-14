package app.backseat.protocol

import kotlinx.serialization.json.Json

object Codec {
    private val json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(r: Request): ByteArray = json.encodeToString(Request.serializer(), r).encodeToByteArray()
    fun encode(r: Reply): ByteArray = json.encodeToString(Reply.serializer(), r).encodeToByteArray()
    fun encode(p: PingInfo): String = json.encodeToString(PingInfo.serializer(), p)

    fun decodeRequest(bytes: ByteArray): Request? =
        decode { json.decodeFromString(Request.serializer(), bytes.decodeToString()) }

    fun decodeReply(bytes: ByteArray): Reply? =
        decode { json.decodeFromString(Reply.serializer(), bytes.decodeToString()) }

    fun decodePing(s: String): PingInfo? =
        decode { json.decodeFromString(PingInfo.serializer(), s) }

    // Malformed input must never throw: bad JSON surfaces as a SerializationException, which is an
    // IllegalArgumentException. Invalid UTF-8 does not throw in decodeToString; it becomes U+FFFD, which is bad JSON.
    private inline fun <T> decode(block: () -> T): T? =
        try {
            block()
        } catch (_: IllegalArgumentException) {
            null
        }
}
