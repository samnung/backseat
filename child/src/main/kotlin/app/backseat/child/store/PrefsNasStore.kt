package app.backseat.child.store

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import app.backseat.child.nas.NasMemory
import app.backseat.child.nas.NasStore
import kotlinx.serialization.json.Json
import java.util.Base64

/** [NasStore] in a file of its own, encrypted as a whole: it holds the password. */
class PrefsNasStore(context: Context, vault: KeyVault = KeystoreVault("backseat.nas")) : NasStore {
    private val prefs = context.getSharedPreferences("backseat_nas", Context.MODE_PRIVATE)
    private val stored = StoredNas(vault) { Log.w("Backseat", it) }

    // Kept, because asking the Keystore is slow and the downloads ask often.
    private var now: NasMemory? = stored.read(prefs.getString(KEY, null))

    override var memory: NasMemory?
        @Synchronized get() = now
        @Synchronized set(value) {
            now = value
            val text = value?.let(stored::write)
            prefs.edit { if (text == null) remove(KEY) else putString(KEY, text) }
        }

    private companion object {
        const val KEY = "nas"
    }
}

/** Apart from the file, so it can be tested without Android. What cannot be read or kept is no sign-in at all. */
class StoredNas(private val vault: KeyVault, private val log: (String) -> Unit) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(stored: String?): NasMemory? {
        if (stored == null) return null
        return try {
            vault.unwrap(Base64.getDecoder().decode(stored))?.let { json.decodeFromString(NasMemory.serializer(), it.decodeToString()) }
        } catch (_: IllegalArgumentException) { // its message could hold the password
            null
        }.also { if (it == null) log("nas: the sign-in cannot be read") }
    }

    fun write(memory: NasMemory): String? {
        val wrapped = vault.wrap(json.encodeToString(NasMemory.serializer(), memory).encodeToByteArray())
        if (wrapped == null) log("nas: the sign-in cannot be kept")
        return wrapped?.let { Base64.getEncoder().encodeToString(it) }
    }
}
