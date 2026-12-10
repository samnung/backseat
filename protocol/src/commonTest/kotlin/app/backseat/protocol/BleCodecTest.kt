package app.backseat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The Bluetooth link's messages. The exact-shape tests pin the JSON the remote's implementer relies on:
 * change one only together with [BLE_LINK_VERSION].
 */
class BleCodecTest {

    private fun ByteArray.text() = decodeToString()

    // --- Constants ---

    @Test fun uuidsAreAsAgreed() {
        assertEquals("83c7cd39-7479-4c3c-8ecb-6078dbac7b74", BLE_SERVICE_UUID)
        assertEquals("83c7cd3a-7479-4c3c-8ecb-6078dbac7b74", BLE_INFO_UUID)
        assertEquals("83c7cd3b-7479-4c3c-8ecb-6078dbac7b74", BLE_TO_PLAYER_UUID)
        assertEquals("83c7cd3c-7479-4c3c-8ecb-6078dbac7b74", BLE_FROM_PLAYER_UUID)
    }

    @Test fun errorCodesAreAsAgreed() {
        assertEquals("bad_message", BleReply.Error.BAD_MESSAGE)
        assertEquals("too_large", BleReply.Error.TOO_LARGE)
        assertEquals("not_paired", BleReply.Error.NOT_PAIRED)
    }

    // --- Exact shapes ---

    @Test fun infoShape() {
        assertEquals("""{"link":1,"protocol":2,"pairing":true}""", BleCodec.encode(BleInfo(pairing = true)).text())
        assertEquals("""{"link":1,"protocol":2,"pairing":false}""", BleCodec.encode(BleInfo(pairing = false)).text())
    }

    @Test fun cmdShape() {
        assertEquals(
            """{"type":"Cmd","command":{"type":"VolumeStep","delta":1}}""",
            BleCodec.encode(BleRequest.Cmd(Command.VolumeStep(1))).text(),
        )
        assertEquals("""{"type":"Cmd","command":{"type":"Play"}}""", BleCodec.encode(BleRequest.Cmd(Command.Play)).text())
    }

    @Test fun getLibraryShape() {
        assertEquals("""{"type":"GetLibrary"}""", BleCodec.encode(BleRequest.GetLibrary).text())
    }

    @Test fun stateShape() {
        val state = PlayerState(videoId = "a", title = "Cars", playing = true, positionMs = 5_000, durationMs = 60_000, volume = 7, volumeMax = 15)
        assertEquals(
            """{"type":"State","state":{"protocolVersion":2,"videoId":"a","title":"Cars","playing":true,""" +
                """"positionMs":5000,"durationMs":60000,"volume":7,"volumeMax":15,"brightness":10,"locked":false,""" +
                """"sleeping":false,"cameraOn":false,"libraryRevision":0,"batteryPercent":null,"charging":false}}""",
            BleCodec.encode(BleReply.State(state)).text(),
        )
    }

    @Test fun stateWithTheBatteryShape() {
        // Two keys added at the end, with defaults: a remote from before ignores them, so BLE_LINK_VERSION stays.
        assertEquals(
            """{"type":"State","state":{"protocolVersion":2,"videoId":null,"title":null,"playing":false,""" +
                """"positionMs":0,"durationMs":0,"volume":0,"volumeMax":0,"brightness":10,"locked":false,""" +
                """"sleeping":false,"cameraOn":false,"libraryRevision":0,"batteryPercent":15,"charging":true}}""",
            BleCodec.encode(BleReply.State(PlayerState(batteryPercent = 15, charging = true))).text(),
        )
    }

    @Test fun stateWithNothingLoadedShowsTheNulls() {
        assertEquals(
            """{"type":"State","state":{"protocolVersion":2,"videoId":null,"title":null,"playing":false,""" +
                """"positionMs":0,"durationMs":0,"volume":0,"volumeMax":0,"brightness":10,"locked":false,""" +
                """"sleeping":false,"cameraOn":false,"libraryRevision":0,"batteryPercent":null,"charging":false}}""",
            BleCodec.encode(BleReply.State(PlayerState())).text(),
        )
    }

    @Test fun libraryShape() {
        val library = LibraryResponse(
            revision = 3,
            continueVideoId = "a",
            sections = listOf(LibrarySection("Movies", listOf(VideoItem("a", "Cars", "Movies", 60_000, 5_000, true)))),
        )
        assertEquals(
            """{"type":"Library","library":{"revision":3,"continueVideoId":"a","sections":[{"name":"Movies",""" +
                """"videos":[{"id":"a","title":"Cars","section":"Movies","durationMs":60000,"positionMs":5000,"playable":true}]}]}}""",
            BleCodec.encode(BleReply.Library(library)).text(),
        )
    }

    @Test fun errorShape() {
        assertEquals("""{"type":"Error","code":"too_large"}""", BleCodec.encode(BleReply.Error(BleReply.Error.TOO_LARGE)).text())
    }

    // --- Round trips ---

    @Test fun everyRequestRoundTrips() {
        listOf(
            BleRequest.Cmd(Command.SeekTo(12_000)),
            BleRequest.Cmd(Command.SetSleep(true)),
            BleRequest.Cmd(Command.PlayVideo("ž/é")),
            BleRequest.GetLibrary,
        ).forEach { assertEquals(it, BleCodec.decodeRequest(BleCodec.encode(it))) }
    }

    @Test fun everyReplyRoundTrips() {
        val library = LibraryResponse(1, null, listOf(LibrarySection("", emptyList())))
        listOf(
            BleReply.State(PlayerState(sleeping = true, cameraOn = true)),
            BleReply.Library(library),
            BleReply.Error(BleReply.Error.NOT_PAIRED),
        ).forEach { assertEquals(it, BleCodec.decodeReply(BleCodec.encode(it))) }
    }

    @Test fun infoRoundTrips() {
        assertEquals(BleInfo(pairing = true), BleCodec.decodeInfo(BleCodec.encode(BleInfo(pairing = true))))
    }

    @Test fun unknownKeysAreIgnored() {
        assertEquals(
            BleRequest.Cmd(Command.Next),
            BleCodec.decodeRequest("""{"type":"Cmd","command":{"type":"Next","x":1},"future":[1,2]}""".encodeToByteArray()),
        )
        assertEquals(
            BleInfo(link = 1, protocol = 3, pairing = false),
            BleCodec.decodeInfo("""{"link":1,"protocol":3,"pairing":false,"name":"x"}""".encodeToByteArray()),
        )
    }

    // --- Malformed input is null, never an exception ---

    @Test fun malformedRequestsAreNull() {
        listOf(
            "", "not json", "[]", "42", "null", "{}",
            """{"type":"Bogus"}""",
            """{"type":"Cmd"}""",
            """{"type":"Cmd","command":{"type":"Bogus"}}""",
            """{"type":"Cmd","command":{"type":"SeekTo","positionMs":"x"}}""",
            """{"type":"Cmd","command":null}""",
            """{"type":"State","state":{}}""", // a reply is not a request
            """{"type":"GetLibrary"""",
        ).forEach { assertNull(BleCodec.decodeRequest(it.encodeToByteArray()), it) }
    }

    @Test fun malformedRepliesAreNull() {
        listOf(
            "", "{", "[]", """{"type":"Bogus"}""", """{"type":"Error"}""", """{"type":"State"}""",
            """{"type":"Library","library":{"revision":"x"}}""",
            """{"type":"GetLibrary"}""", // a request is not a reply
        ).forEach { assertNull(BleCodec.decodeReply(it.encodeToByteArray()), it) }
    }

    @Test fun malformedInfoIsNull() {
        listOf("", "[]", "{}", """{"link":"x","protocol":2,"pairing":true}""", """{"link":1,"protocol":2}""")
            .forEach { assertNull(BleCodec.decodeInfo(it.encodeToByteArray()), it) }
    }

    @Test fun bytesThatAreNotUtf8AreNull() {
        val invalid = byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte())
        assertNull(BleCodec.decodeRequest(invalid))
        assertNull(BleCodec.decodeReply(invalid))
        assertNull(BleCodec.decodeInfo(invalid))
        assertNull(BleCodec.decodeRequest(ByteArray(0)))
    }
}
