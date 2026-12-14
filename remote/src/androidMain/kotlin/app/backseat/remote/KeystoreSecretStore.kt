package app.backseat.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.core.content.edit
import app.backseat.remote.pairing.SecretStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.io.encoding.Base64

/**
 * The secret in the app's preferences file `remote_secret`, encrypted with an AES-256-GCM key held in
 * the Android Keystore under [ALIAS] and made on first use. The key never leaves the Keystore, so a
 * copy of the app's files alone does not give the secret. The value is Base64 of `iv (12) | cipher
 * text and tag`.
 *
 * Any failure (a Keystore that lost the key, a damaged value) reads as null: pair again. The same
 * pattern as the player's `KeystoreVault`; the two apps share no code.
 */
class KeystoreSecretStore(context: Context) : SecretStore {
    private val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    // Synchronized so two first uses at once cannot each make a key, the second replacing the first.
    @Synchronized
    override fun read(): String? {
        val stored = preferences.getString(VALUE_KEY, null) ?: return null
        return attempt {
            val wrapped = Base64.Default.decode(stored)
            if (wrapped.size < IV_BYTES + TAG_BITS / 8) return@attempt null
            val key = key(create = false) ?: return@attempt null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, wrapped, 0, IV_BYTES))
            cipher.doFinal(wrapped, IV_BYTES, wrapped.size - IV_BYTES).decodeToString()
        }
    }

    @Synchronized
    override fun write(value: String?) {
        val wrapped = value?.let { plain ->
            attempt {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                // The Keystore draws the IV itself; it refuses one given by the caller.
                cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
                val iv = cipher.iv
                check(iv.size == IV_BYTES) { "IV of ${iv.size} bytes" }
                Base64.Default.encode(iv + cipher.doFinal(plain.encodeToByteArray()))
            }
        }
        // A value that could not be encrypted removes the old one rather than leave it in place. Written
        // at once (commit, not apply): a pairing the player kept must not be lost if the app dies now.
        preferences.edit(commit = true) { if (wrapped == null) remove(VALUE_KEY) else putString(VALUE_KEY, wrapped) }
    }

    private fun key(create: Boolean): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    // Only the exception's class is logged: its message could carry data.
    private inline fun attempt(work: () -> String?): String? = try {
        work()
    } catch (e: Exception) {
        Log.w(TAG, "secret store failed: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "Backseat"
        const val PREFERENCES = "remote_secret"
        const val VALUE_KEY = "value"
        const val ALIAS = "backseat.remote.pairing"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
