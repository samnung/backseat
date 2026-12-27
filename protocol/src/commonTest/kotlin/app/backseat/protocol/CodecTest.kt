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
            Command.SetEpisodeLimit(2), Command.SetEpisodeLimit(null),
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
        // 3 since the pairing and the encrypted link. Once an app with 3 is out, bump it with every new command,
        // and with a state field an older build cannot do without; the battery's have defaults and need no bump.
        assertEquals(3, PROTOCOL_VERSION)
    }

    // --- The battery: two fields with defaults, so builds with and without them work together ---

    @Test fun theBatteryRoundTrips() {
        val m = Reply.State(PlayerState(batteryPercent = 82, charging = true))
        assertEquals(m, Codec.decodeReply(Codec.encode(m)))
    }

    @Test fun aStateFromAPlayerWithoutTheBatteryDecodesWithTheDefaults() {
        // Exactly what a player of this protocol from before the battery sends.
        val old = """{"type":"State","state":{"protocolVersion":3,"videoId":"a","title":"Cars","playing":true,""" +
            """"positionMs":5000,"durationMs":60000,"volume":7,"volumeMax":15,"brightness":10,"locked":false,""" +
            """"sleeping":false,"cameraOn":false,"night":false,"nightAvailable":false,"soundAvailable":false,"libraryRevision":3}}"""
        val decoded = assertNotNull(Codec.decodeReply(old.encodeToByteArray())) as Reply.State
        assertNull(decoded.state.batteryPercent)
        assertEquals(false, decoded.state.charging)
        assertEquals(
            PlayerState(videoId = "a", title = "Cars", playing = true, positionMs = 5_000, durationMs = 60_000, volume = 7, volumeMax = 15, libraryRevision = 3),
            decoded.state,
        )
    }

    @Test fun aStateWithKeysTheRemoteDoesNotKnowIsAccepted() {
        // What a remote from before the battery does with its two keys: ignores them, as any key it does not know.
        val newer = """{"type":"State","state":{"protocolVersion":3,"volume":7,"future":{"x":1},"later":true}}"""
        val decoded = assertNotNull(Codec.decodeReply(newer.encodeToByteArray())) as Reply.State
        assertEquals(PlayerState(volume = 7), decoded.state)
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
