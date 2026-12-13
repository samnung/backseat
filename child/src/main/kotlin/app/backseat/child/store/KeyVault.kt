package app.backseat.child.store

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts what the store keeps of the paired remotes. Either call gives null when it cannot do its work. */
interface KeyVault {
    fun wrap(plain: ByteArray): ByteArray?
    fun unwrap(wrapped: ByteArray): ByteArray?
}

/**
 * [KeyVault] with an AES-256-GCM key held in the Android Keystore under [alias], made on first use.
 * The key never leaves the Keystore, so a copy of the app's files alone does not give the remotes'
 * keys. A wrapped value is `iv (12) | cipher text and tag`.
 *
 * Any failure (a Keystore that lost the key, a damaged value) is null: the player has to keep playing.
 */
class KeystoreVault(private val alias: String = "backseat.remotes") : KeyVault {

    // Synchronized so two first uses at once cannot each make a key, the second replacing the first.
    @Synchronized
    override fun wrap(plain: ByteArray): ByteArray? = attempt {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // The Keystore draws the IV itself; it refuses one given by the caller.
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "IV of ${iv.size} bytes" }
        iv + cipher.doFinal(plain)
    }

    @Synchronized
    override fun unwrap(wrapped: ByteArray): ByteArray? = attempt {
        if (wrapped.size < IV_BYTES + TAG_BITS / 8) return null
        val key = key(create = false) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, wrapped, 0, IV_BYTES))
        cipher.doFinal(wrapped, IV_BYTES, wrapped.size - IV_BYTES)
    }

    private fun key(create: Boolean): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    // Only the exception's class is logged: its message could carry data.
    private inline fun attempt(work: () -> ByteArray?): ByteArray? = try {
        work()
    } catch (e: Exception) {
        Log.w(TAG, "key vault failed: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "Backseat"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
