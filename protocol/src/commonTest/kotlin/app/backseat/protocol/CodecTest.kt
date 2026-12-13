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
            Command.SetLock(true), Command.SetSleep(true), Command.SetCamera(false),
        ).forEach { assertEquals(it, Codec.decodeCommand(Codec.encode(it))) }
    }

    @Test fun commandTypeIsSimpleName() {
        assertEquals("VolumeStep", Regex(""""type":"(\w+)"""").find(Codec.encode(Command.VolumeStep(1)))?.groupValues?.get(1))
    }

    @Test fun stateRoundTrips() {
        val m = ServerMessage.State(PlayerState(videoId = "a", playing = true, volume = 7, volumeMax = 15))
        assertEquals(m, Codec.decodeServerMessage(Codec.encode(m)))
    }

    @Test fun errorRoundTrips() {
        val m = ServerMessage.Error("bad_message")
        assertEquals(m, Codec.decodeServerMessage(Codec.encode(m)))
    }

    @Test fun stateDefaultsSurviveRoundTrip() {
        val m = ServerMessage.State(PlayerState())
        val decoded = assertNotNull(Codec.decodeServerMessage(Codec.encode(m))) as ServerMessage.State
        assertEquals(BRIGHTNESS_MAX, decoded.state.brightness)
        assertEquals(PROTOCOL_VERSION, decoded.state.protocolVersion)
    }

    @Test fun versionIsThree() {
        // 3 since the pairing and the encrypted link; bump it with every new command or state field.
        assertEquals(3, PROTOCOL_VERSION)
    }

    @Test fun cameraFramesAreAtMost64Kb() {
        // One value for the Android's server and the remote's connector, so the two cannot drift.
        assertEquals(64 * 1024, CAMERA_MAX_FRAME_BYTES)
    }

    @Test fun unknownTypeIsNull() = assertNull(Codec.decodeCommand("""{"type":"Bogus"}"""))

    @Test fun garbageIsNull() {
        assertNull(Codec.decodeCommand("not json"))
        assertNull(Codec.decodeServerMessage(""))
        assertNull(Codec.decodeCommand(""))
        assertNull(Codec.decodeLibrary(""))
    }

    @Test fun wrongShapesAreNull() {
        assertNull(Codec.decodeCommand("[]"))
        assertNull(Codec.decodeCommand("42"))
        assertNull(Codec.decodeCommand("null"))
        assertNull(Codec.decodeCommand("{}"))
        assertNull(Codec.decodeCommand("""{"type":"SeekTo","positionMs":"x"}"""))
        assertNull(Codec.decodeCommand("""{"type":"SeekTo"}"""))
        assertNull(Codec.decodeServerMessage("""{"type":"Bogus"}"""))
        assertNull(Codec.decodeLibrary("[]"))
        assertNull(Codec.decodeLibrary("""{"revision":"x"}"""))
    }

    @Test fun unknownFieldIsIgnored() = assertEquals(
        Command.VolumeStep(1),
        Codec.decodeCommand("""{"type":"VolumeStep","delta":1,"future":true}"""),
    )

    @Test fun libraryRoundTrips() {
        val a = VideoItem("a", "Cars", "Movies", 60_000, 5_000, true)
        val b = VideoItem("b", "Planes", "Movies", 90_000, 0, false)
        val l = LibraryResponse(3, "a", listOf(LibrarySection("Movies", listOf(a, b))))
        assertEquals(l, Codec.decodeLibrary(Codec.encode(l)))
    }
}
