package app.backseat.child.store

import app.backseat.child.nas.NasAccount
import app.backseat.child.nas.NasMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class StoredNasTest {
    private class Vault(var works: Boolean = true) : KeyVault {
        private fun turned(bytes: ByteArray) = ByteArray(bytes.size) { (bytes[it].toInt() xor 0x5a).toByte() }
        override fun wrap(plain: ByteArray) = if (works) turned(plain) else null
        override fun unwrap(wrapped: ByteArray) = if (works) turned(wrapped) else null
    }

    private val vault = Vault()
    private val log = mutableListOf<String>()
    private val stored = StoredNas(vault) { log += it }
    private val memory = NasMemory(NasAccount("nas.local", "Pořady", "me", "secret-Ž"), "id", "TV", mapOf("Krtek" to setOf("TV/Krtek/1.mp4|5"), "New" to emptySet()))

    @Test fun comesBackAsItWas() = assertEquals(memory, stored.read(stored.write(memory)))

    @Test fun nothingReadableIsWrittenOrLogged() {
        val text = stored.write(memory)!!
        assertFalse("secret" in text || "secret" in Base64.getDecoder().decode(text).decodeToString())
        stored.read("not base64 secret!")
        stored.read(Base64.getEncoder().encodeToString("secret".encodeToByteArray()))
        assertFalse(log.any { "secret" in it } || "secret" in memory.toString())
    }

    @Test fun aLostKeyMeansSigningInAgain() {
        val text = stored.write(memory)
        vault.works = false
        assertNull(stored.read(text))
        assertNull("never kept unencrypted", stored.write(memory))
        assertNull(stored.read(null))
    }
}
