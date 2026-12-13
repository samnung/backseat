package app.backseat.remote.pairing

import app.backseat.protocol.secure.Pairing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where a platform keeps one secret string: the Keychain on iOS, the Keystore on Android, a file on
 * the desktop. Neither call throws: what cannot be read is null, and a write that fails is dropped,
 * leaving the old value or none, never part of the new one. Neither logs the value. Public so that
 * Swift can implement it.
 */
interface SecretStore {
    fun read(): String?

    /** Replaces the value; null removes it. */
    fun write(value: String?)
}

/** Keeps the secret for as long as the object lives. */
class MemorySecretStore(private var value: String? = null) : SecretStore {
    override fun read(): String? = value

    override fun write(value: String?) {
        this.value = value
    }
}

/**
 * The remote's one pairing, kept in [secrets] as `{"player":…,"remote":…,"key":"<64 hex>"}`. Read once,
 * when the store is made; anything unreadable counts as no pairing, so a damaged value means "pair
 * again", never a crash.
 */
class PairingStore(private val secrets: SecretStore) {
    private val _current = MutableStateFlow(decode(secrets.read()))

    /** The pairing as [pairing] last set it. */
    val current: StateFlow<Pairing?> = _current.asStateFlow()

    var pairing: Pairing?
        get() = _current.value
        set(value) {
            secrets.write(value?.let(::encode))
            _current.value = value
        }
}

@Serializable
private class StoredPairing(val player: String, val remote: String, val key: String)

private val json = Json { ignoreUnknownKeys = true }

private fun encode(pairing: Pairing): String =
    json.encodeToString(StoredPairing.serializer(), StoredPairing(pairing.playerId, pairing.remoteId, pairing.key.toHex()))

// Every failure is null, and nothing of the value goes into a log: it holds the key.
private fun decode(text: String?): Pairing? {
    if (text == null) return null
    return try {
        val stored = json.decodeFromString(StoredPairing.serializer(), text)
        val key = stored.key.hexToBytes() ?: return null
        Pairing(stored.player, stored.remote, key) // checks the ids and the key's size
    } catch (_: IllegalArgumentException) { // SerializationException is one too
        null
    }
}

private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** Lowercase hex as [toHex] writes it; null for anything else. */
private fun String.hexToBytes(): ByteArray? {
    if (length % 2 != 0 || any { it !in '0'..'9' && it !in 'a'..'f' }) return null
    return ByteArray(length / 2) { substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
