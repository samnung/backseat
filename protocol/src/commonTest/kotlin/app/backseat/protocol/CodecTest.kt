package app.backseat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CodecTest {
    @Test fun everyCommandRoundTrips() {
        listOf(
            Command.Play, Command.Pause, Command.TogglePlay, Command.Next, Command.Previous, Command.Stop,
            Command.SeekTo(12_000), Command.SeekBy(-SEEK_STEP_MS), Command.PlayVideo("abc"),
            Command.VolumeStep(1), Command.BrightnessStep(-1),
            Command.SetLock(true), Command.SetSleep(true), Command.SetCamera(false), Command.SetNight(true),
        ).forEach { assertEquals(Request.Cmd(it), Codec.decodeRequest(Codec.encode(Request.Cmd(it)))) }
    }

    @Test fun commandTypeIsSimpleName() {
        val text = Codec.encode(Request.Cmd(Command.VolumeStep(1))).decodeToString()
        assertEquals("VolumeStep", Regex(""""command":\{"type":"(\w+)"""").find(text)?.groupValues?.get(1))
    }

    @Test fun stateDefaultsSurviveRoundTrip() {
        val decoded = assertNotNull(Codec.decodeReply(Codec.encode(Reply.State(PlayerState())))) as Reply.State
        assertEquals(BRIGHTNESS_MAX, decoded.state.brightness)
        assertEquals(PROTOCOL_VERSION, decoded.state.protocolVersion)
    }

    @Test fun versionIsThree() {
        // 3 since the pairing and the encrypted link; bump it with every new command or state field once an
        // app with 3 is out (the night setting came before that).
        assertEquals(3, PROTOCOL_VERSION)
    }

    @Test fun cameraFramesAreAtMost64Kb() {
        // One value for the Android's server and the remote's connector, so the two cannot drift.
        assertEquals(64 * 1024, CAMERA_MAX_FRAME_BYTES)
    }

    private fun request(text: String) = Codec.decodeRequest(text.encodeToByteArray())

    @Test fun unknownCommandTypeIsNull() = assertNull(request("""{"type":"Cmd","command":{"type":"Bogus"}}"""))

    @Test fun garbageIsNull() {
        assertNull(request("not json"))
        assertNull(request(""))
    }

    @Test fun wrongCommandShapesAreNull() {
        assertNull(request("""{"type":"Cmd","command":{"type":"SeekTo","positionMs":"x"}}"""))
        assertNull(request("""{"type":"Cmd","command":{"type":"SeekTo"}}"""))
        assertNull(request("""{"type":"Cmd","command":null}"""))
        assertNull(request("""{"type":"Cmd"}"""))
        assertNull(Codec.decodeReply("""{"type":"Library","library":{"revision":"x"}}""".encodeToByteArray()))
    }

    @Test fun unknownFieldIsIgnored() = assertEquals(
        Request.Cmd(Command.VolumeStep(1)),
        request("""{"type":"Cmd","command":{"type":"VolumeStep","delta":1,"future":true},"x":[1]}"""),
    )

    @Test fun libraryRoundTrips() {
        val a = VideoItem("a", "Cars", "Movies", 60_000, 5_000, true)
        val b = VideoItem("b", "Planes", "Movies", 90_000, 0, false)
        val l = LibraryResponse(3, "a", listOf(LibrarySection("Movies", listOf(a, b))))
        assertEquals(Reply.Library(l), Codec.decodeReply(Codec.encode(Reply.Library(l))))
    }
}
