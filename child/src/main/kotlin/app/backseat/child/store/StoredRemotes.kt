package app.backseat.child.store

import app.backseat.child.pairing.PairedRemote
import app.backseat.child.pairing.PairedRemotes
import java.util.Base64

/**
 * The paired remotes as the store keeps them: the encoded list, wrapped by [vault], in Base64.
 * Apart from the store's file, so it can be tested without Android.
 *
 * It fails closed both ways: what cannot be read is an empty list, and a list that cannot be kept
 * removes what was kept before. Remotes may have to pair again, but one that was removed never
 * comes back after a restart.
 */
class StoredRemotes(private val vault: KeyVault, private val log: (String) -> Unit) {

    /** The list in [stored]; empty when there is none, or when it cannot be read (the vault lost its key). */
    fun read(stored: String?): List<PairedRemote> {
        if (stored == null) return emptyList()
        val plain = base64(stored)?.let(vault::unwrap)
        if (plain == null) {
            log("the paired remotes cannot be read")
            return emptyList()
        }
        return PairedRemotes.decode(plain.decodeToString())
    }

    /** The text to keep for [remotes], or null to remove the stored entry. */
    fun write(remotes: List<PairedRemote>): String? {
        // An empty list needs no vault, so forgetting every remote works even when the vault does not.
        if (remotes.isEmpty()) return null
        val wrapped = vault.wrap(PairedRemotes.encode(remotes).encodeToByteArray())
        if (wrapped == null) {
            // The old list may hold a remote just removed: better none than that one back after a restart.
            log("the paired remotes cannot be kept; the stored ones are dropped")
            return null
        }
        return Base64.getEncoder().encodeToString(wrapped)
    }

    private fun base64(text: String): ByteArray? = try {
        Base64.getDecoder().decode(text)
    } catch (_: IllegalArgumentException) {
        null
    }
}
