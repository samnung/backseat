package app.backseat.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The version 3 messages, the same over Wi-Fi and Bluetooth. The exact shapes are what the other side relies on. */
class MessagesTest {

    private fun ByteArray.text() = decodeToString()

    @Test fun numbersAndPathsAreAsAgreed() {
        assertEquals(3, PROTOCOL_VERSION)
        assertEquals(2, BLE_LINK_VERSION)
        assertEquals("/v3/ping", Paths.PING)
        assertEquals("/v3/pair", Paths.PAIR)
        assertEquals("/v3/control", Paths.CONTROL)
        assertEquals("/v3/camera", Paths.CAMERA)
    }

    @Test fun errorCodesAreAsAgreed() {
        assertEquals("bad_message", Reply.Error.BAD_MESSAGE)
        assertEquals("too_large", Reply.Error.TOO_LARGE)
    }

    @Test fun getThumbShape() {
        assertEquals("""{"type":"GetThumb","videoId":"a/b"}""", Codec.encode(Request.GetThumb("a/b")).text())
    }

    @Test fun otherShapes() {
        assertEquals("""{"type":"GetLibrary"}""", Codec.encode(Request.GetLibrary).text())
        assertEquals("""{"type":"Cmd","command":{"type":"Play"}}""", Codec.encode(Request.Cmd(Command.Play)).text())
        assertEquals("""{"type":"Error","code":"bad_message"}""", Codec.encode(Reply.Error(Reply.Error.BAD_MESSAGE)).text())
        assertEquals("""{"type":"Thumb","videoId":"v","jpeg":null}""", Codec.encode(thumbReply("v", null)).text())
    }

    @Test fun commandShape() {
        assertEquals(
            """{"type":"Cmd","command":{"type":"VolumeStep","delta":1}}""",
            Codec.encode(Request.Cmd(Command.VolumeStep(1))).text(),
        )
    }

    @Test fun stateShape() {
        val state = PlayerState(
            videoId = "a", title = "Cars", playing = true, positionMs = 5_000, durationMs = 60_000, volume = 7, volumeMax = 15,
        )
        assertEquals(
            """{"type":"State","state":{"protocolVersion":3,"videoId":"a","title":"Cars","playing":true,""" +
                """"positionMs":5000,"durationMs":60000,"volume":7,"volumeMax":15,"brightness":10,"locked":false,""" +
                """"sleeping":false,"cameraOn":false,"night":false,"nightAvailable":false,"soundAvailable":false,"libraryRevision":0,"batteryPercent":null,"charging":false,"filesAvailable":false,"takesFiles":false,"fetchesFromNas":false,"limitsEpisodes":false,"episodesLeft":null,"episodesOver":false}}""",
            Codec.encode(Reply.State(state)).text(),
        )
    }

    @Test fun stateWithNothingLoadedShowsTheNulls() {
        assertEquals(
            """{"type":"State","state":{"protocolVersion":3,"videoId":null,"title":null,"playing":false,""" +
                """"positionMs":0,"durationMs":0,"volume":0,"volumeMax":0,"brightness":10,"locked":false,""" +
                """"sleeping":false,"cameraOn":false,"night":false,"nightAvailable":false,"soundAvailable":false,"libraryRevision":0,"batteryPercent":null,"charging":false,"filesAvailable":false,"takesFiles":false,"fetchesFromNas":false,"limitsEpisodes":false,"episodesLeft":null,"episodesOver":false}}""",
            Codec.encode(Reply.State(PlayerState())).text(),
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
            Codec.encode(Reply.Library(library)).text(),
        )
    }

    @Test fun everyRequestRoundTrips() {
        listOf(
            Request.Cmd(Command.SeekTo(12_000)),
            Request.Cmd(Command.PlayVideo("ž/é")),
            Request.Cmd(Command.SetSleep(true)),
            Request.GetLibrary,
            Request.GetThumb("a/b"),
        ).forEach { assertEquals(it, Codec.decodeRequest(Codec.encode(it))) }
    }

    @Test fun everyReplyRoundTrips() {
        val library = LibraryResponse(1, null, listOf(LibrarySection("", emptyList())))
        listOf(
            Reply.State(PlayerState(sleeping = true, cameraOn = true)),
            Reply.Library(library),
            thumbReply("v", byteArrayOf(1, 2, 3)),
            thumbReply("v", null),
            Reply.Error(Reply.Error.TOO_LARGE),
        ).forEach { assertEquals(it, Codec.decodeReply(Codec.encode(it))) }
    }

    @Test fun thumbnailBytesRoundTrip() {
        val reply = thumbReply("v", byteArrayOf(1, 2, 3))
        assertEquals("AQID", reply.jpeg)
        assertContentEquals(byteArrayOf(1, 2, 3), reply.bytes())
        assertNull(thumbReply("v", null).bytes())
    }

    @Test fun thumbnailThatIsNotBase64HasNoBytes() {
        assertNull(Reply.Thumb("v", "not base64!!").bytes())
    }

    @Test fun pingShape() {
        assertEquals(
            """{"protocol":3,"player":"00112233445566ff","pairing":true}""",
            Codec.encode(PingInfo(player = "00112233445566ff", pairing = true)),
        )
    }

    @Test fun pingRoundTrips() {
        val ping = PingInfo(player = "00112233445566ff", pairing = false)
        assertEquals(ping, Codec.decodePing(Codec.encode(ping)))
    }

    @Test fun unknownFieldsAreIgnored() {
        assertEquals(
            Request.GetThumb("a"),
            Codec.decodeRequest("""{"type":"GetThumb","videoId":"a","x":1}""".encodeToByteArray()),
        )
        assertEquals(
            PingInfo(protocol = 4, player = "p", pairing = true),
            Codec.decodePing("""{"protocol":4,"player":"p","pairing":true,"future":[1]}"""),
        )
    }

    @Test fun malformedInputIsNull() {
        val invalid = byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte())
        listOf("", "not json", "[]", "null", "{}", """{"type":"Bogus"}""", """{"type":"GetThumb"}""", """{"type":"Error"}""").forEach {
            assertNull(Codec.decodeRequest(it.encodeToByteArray()), it)
            assertNull(Codec.decodeReply(it.encodeToByteArray()), it)
        }
        assertNull(Codec.decodeRequest(invalid))
        assertNull(Codec.decodeReply(invalid))
        assertNull(Codec.decodeRequest(ByteArray(0)))
        listOf("", "[]", "{}", """{"protocol":3}""", """{"protocol":"x","player":"p","pairing":true}""")
            .forEach { assertNull(Codec.decodePing(it), it) }
    }

    @Test fun aReplyIsNotARequest() {
        assertNull(Codec.decodeRequest(Codec.encode(Reply.Error("x"))))
        assertNull(Codec.decodeReply(Codec.encode(Request.GetLibrary)))
    }
}
