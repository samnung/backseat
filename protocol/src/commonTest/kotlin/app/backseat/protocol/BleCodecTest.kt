package app.backseat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The Bluetooth link's info characteristic. The exact-shape tests pin the JSON the remote's implementer relies on:
 * change one only together with [BLE_LINK_VERSION].
 */
class BleCodecTest {

    private val PLAYER_ID = "00112233445566ff"

    private fun ByteArray.text() = decodeToString()

    @Test fun uuidsAreAsAgreed() {
        assertEquals("83c7cd39-7479-4c3c-8ecb-6078dbac7b74", BLE_SERVICE_UUID)
        assertEquals("83c7cd4a-7479-4c3c-8ecb-6078dbac7b74", BLE_INFO_UUID)
        assertEquals("83c7cd4b-7479-4c3c-8ecb-6078dbac7b74", BLE_TO_PLAYER_UUID)
        assertEquals("83c7cd4c-7479-4c3c-8ecb-6078dbac7b74", BLE_FROM_PLAYER_UUID)
    }

    @Test fun infoShape() {
        assertEquals(
            """{"link":2,"protocol":3,"pairing":false,"player":"00112233445566ff"}""",
            BleCodec.encode(BleInfo(pairing = false, player = PLAYER_ID)).text(),
        )
        assertEquals(
            """{"link":2,"protocol":3,"pairing":true,"player":"00112233445566ff"}""",
            BleCodec.encode(BleInfo(pairing = true, player = PLAYER_ID)).text(),
        )
    }

    @Test fun infoRoundTrips() {
        val info = BleInfo(pairing = true, player = PLAYER_ID)
        assertEquals(info, BleCodec.decodeInfo(BleCodec.encode(info)))
    }

    @Test fun unknownKeysAreIgnored() {
        assertEquals(
            BleInfo(link = 1, protocol = 3, pairing = false, player = PLAYER_ID),
            BleCodec.decodeInfo("""{"link":1,"protocol":3,"pairing":false,"player":"00112233445566ff","name":"x"}""".encodeToByteArray()),
        )
    }

    @Test fun malformedInfoIsNull() {
        listOf("", "[]", "{}", """{"link":"x","protocol":3,"pairing":true,"player":"p"}""", """{"link":2,"protocol":3,"pairing":true}""")
            .forEach { assertNull(BleCodec.decodeInfo(it.encodeToByteArray()), it) }
    }

    @Test fun bytesThatAreNotUtf8AreNull() {
        assertNull(BleCodec.decodeInfo(byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte())))
        assertNull(BleCodec.decodeInfo(ByteArray(0)))
    }
}
