package app.backseat.remote.videos

import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AppleLabelsTest {
    private val files = FakeFileSystem()
    private val path = "/v.mp4".toPath()

    private fun number(value: Int) = ByteArray(4) { (value shr (24 - 8 * it)).toByte() }
    private fun box(name: String, vararg inside: ByteArray): ByteArray {
        val body = inside.fold(ByteArray(0)) { all, more -> all + more }
        return number(8 + body.size) + name.encodeToByteArray() + body
    }

    /** What describes a track's pictures: 78 bytes of size and so on, then the decoder's settings. */
    private fun track(label: String, settings: ByteArray) =
        box("trak", box("tkhd", ByteArray(84)), box("mdia", box("minf", box("stbl", box("stsd", number(0), number(1), box(label, ByteArray(78), settings))))))

    private fun avcC(sets: Int) = box("avcC", byteArrayOf(1, 77, 64, 40, -1, (0xE0 or sets).toByte(), 0, 2, 39, 77))
    private fun hvcC(arrays: Int) = box("hvcC", ByteArray(22).also { it[0] = 1 } + arrays.toByte() + byteArrayOf(1, 2, 3))
    private fun film(vararg tracks: ByteArray) = box("ftyp", ByteArray(8)) + box("free") + box("moov", box("mvhd", ByteArray(100)), *tracks) + box("mdat", "avc3 hev1".encodeToByteArray())

    private fun put(bytes: ByteArray) = files.write(path) { write(bytes) }
    private fun relabelled(): ByteArray {
        relabelForApple(files, path)
        return files.read(path) { readByteArray() }
    }

    @Test fun theLabelsAppleRefusesAreChangedAndNothingElse() {
        for ((theirs, apples, settings) in listOf(Triple("avc3", "avc1", avcC(1)), Triple("hev1", "hvc1", hvcC(3)))) {
            val sound = track("mp4a", box("esds", ByteArray(20)))
            put(film(sound, track(theirs, settings)))
            assertEquals(true, refusedByApple(files, path), theirs)
            assertContentEquals(film(sound, track(apples, settings)), relabelled())
            assertFalse(refusedByApple(files, path))
        }
    }

    /** Then Apple could not find the settings at all: it does not look for them among the pictures. */
    @Test fun withoutTheSettingsInTheirPlaceItStaysAsItIs() {
        for (track in listOf(track("avc3", avcC(0)), track("hev1", hvcC(0)), track("avc3", box("else")))) {
            put(film(track))
            assertFalse(refusedByApple(files, path))
            assertContentEquals(film(track), relabelled())
        }
    }

    @Test fun otherAndBrokenFilesAreLeftAlone() {
        val good = film(track("avc3", avcC(1)))
        val wrongs = listOf(
            film(track("avc1", avcC(1))), ByteArray(0), "RIFF of an old film".encodeToByteArray(), ByteArray(4000),
            number(0) + "moov".encodeToByteArray(), number(1) + "moov".encodeToByteArray() + ByteArray(8) { -1 },
            box("moov", number(3) + "trak".encodeToByteArray()), box("moov", number(Int.MAX_VALUE) + "trak".encodeToByteArray()),
        ) + (1 until good.size - 30 step 7).map { good.copyOf(it) }
        for (wrong in wrongs) {
            put(wrong)
            assertFalse(refusedByApple(files, path))
            assertContentEquals(wrong, relabelled())
        }
        assertFalse(refusedByApple(files, "/nothing.mp4".toPath()))
    }

    @Test fun aLongFilmWithItsDescriptionAtTheEndIsFoundToo() {
        // A box whose size needs 8 bytes, as a film's pictures over 4 GB do.
        val pictures = number(1) + "mdat".encodeToByteArray() + number(0) + number(16 + 50) + ByteArray(50)
        put(box("ftyp", ByteArray(8)) + pictures + box("moov", track("avc3", avcC(1))))
        assertEquals(true, refusedByApple(files, path))
    }
}
