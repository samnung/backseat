package app.backseat.remote.pairing

import app.backseat.protocol.secure.Pairing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class PairingStoreTest {
    private val key = ByteArray(32) { (it * 7 + 1).toByte() }
    private val keyHex = key.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    private val pairing = Pairing("0123456789abcdef", "fedcba9876543210", key)

    private fun stored(player: String = "0123456789abcdef", remote: String = "fedcba9876543210", key: String = keyHex) =
        """{"player":"$player","remote":"$remote","key":"$key"}"""

    @Test fun aPairingIsKeptAsOneJsonStringAndReadBack() {
        val secrets = MemorySecretStore()
        PairingStore(secrets).pairing = pairing

        val json = Json.parseToJsonElement(assertNotNull(secrets.read())).jsonObject
        assertEquals(
            mapOf("player" to JsonPrimitive("0123456789abcdef"), "remote" to JsonPrimitive("fedcba9876543210"), "key" to JsonPrimitive(keyHex)),
            json.toMap(),
        )

        val read = assertNotNull(PairingStore(secrets).pairing)
        assertEquals("0123456789abcdef", read.playerId)
        assertEquals("fedcba9876543210", read.remoteId)
        assertContentEquals(key, read.key)
    }

    @Test fun settingNullClearsIt() {
        val secrets = MemorySecretStore(stored())
        val store = PairingStore(secrets)
        assertNotNull(store.pairing)

        store.pairing = null

        assertNull(store.pairing)
        assertNull(secrets.read())
        assertNull(PairingStore(secrets).pairing)
    }

    @Test fun anythingUnreadableIsNull() {
        val unreadable = listOf(
            "not json at all",
            "",
            "[]",
            """{"player":"0123456789abcdef","remote":"fedcba9876543210"}""",
            stored(key = keyHex.dropLast(2)), // 31 bytes
            stored(key = keyHex + "00"), // 33 bytes
            stored(key = keyHex.dropLast(1)), // an odd number of characters
            stored(key = "zz" + keyHex.drop(2)), // not hex
            stored(player = "0123456789ABCDEF"), // capitals: not an id
            stored(remote = "fedcba987654321"), // 15 characters
            stored(player = "0123456789abcdeg"),
        )
        for (text in unreadable) {
            assertNull(PairingStore(MemorySecretStore(text)).pairing, text)
        }
        assertNull(PairingStore(MemorySecretStore()).pairing)
    }

    @Test fun currentFollowsThePairing() {
        val store = PairingStore(MemorySecretStore(stored()))
        assertEquals("fedcba9876543210", store.current.value?.remoteId)

        store.pairing = null
        assertNull(store.current.value)

        store.pairing = pairing
        assertSame(pairing, store.current.value)
    }
}
