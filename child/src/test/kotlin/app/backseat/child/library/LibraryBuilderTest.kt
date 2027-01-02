package app.backseat.child.library

import app.backseat.protocol.LibraryResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryBuilderTest {

    private fun file(relativePath: String, displayName: String, durationMs: Long = 60_000, playable: Boolean = true) =
        VideoFile(
            id = LibraryBuilder.videoId(relativePath, displayName),
            uri = "content://media/external/video/media/$displayName",
            relativePath = relativePath,
            displayName = displayName,
            durationMs = durationMs,
            playable = playable,
        )

    private fun build(
        vararg files: VideoFile,
        positions: Map<String, Long> = emptyMap(),
        unplayable: Set<String> = emptySet(),
        lastVideoId: String? = null,
    ): LibraryResponse = LibraryBuilder.build(files.toList(), positions, unplayable, lastVideoId, 1)

    @Test fun sectionsComeFromSubfolders() {
        val lib = build(file("Movies/", "b.mp4"), file("Movies/Cartoons/", "a.mp4"), file("Movies/A/B/", "c.mkv"))
        assertEquals(listOf("", "A/B", "Cartoons"), lib.sections.map { it.name })
    }

    @Test fun sectionOfCases() {
        assertEquals("", LibraryBuilder.sectionOf("Movies/"))
        assertEquals("Cartoons", LibraryBuilder.sectionOf("Movies/Cartoons/"))
        assertEquals("A/B", LibraryBuilder.sectionOf("Movies/A/B/"))
    }

    @Test fun sectionsAreSortedByNameWithRootFirst() {
        val lib = build(file("Movies/Zoo/", "a.mp4"), file("Movies/", "a.mp4"), file("Movies/Art/", "a.mp4"))
        assertEquals(listOf("", "Art", "Zoo"), lib.sections.map { it.name })
        assertEquals(listOf("Art"), lib.sections[1].videos.map { it.section })
    }

    @Test fun titlesDropExtension() = assertEquals("Farm animals 03", LibraryBuilder.title("Farm animals 03.mp4"))
    @Test fun titleKeepsInnerDots() = assertEquals("Ep. 1", LibraryBuilder.title("Ep. 1.webm"))
    @Test fun titleWithSeveralDots() = assertEquals("a.b.c", LibraryBuilder.title("a.b.c.mp4"))
    @Test fun titleWithoutExtensionIsUnchanged() = assertEquals("clip", LibraryBuilder.title("clip"))

    @Test fun numbersSortNaturally() {
        val lib = build(file("Movies/", "Episode 10.mp4"), file("Movies/", "Episode 2.mp4"))
        assertEquals(listOf("Episode 2", "Episode 10"), lib.sections[0].videos.map { it.title })
    }

    @Test fun titlesDifferingOnlyByNumberSortByNumber() {
        val lib = build(file("Movies/", "3.mp4"), file("Movies/", "20.mp4"), file("Movies/", "100.mp4"), file("Movies/", "1.mp4"))
        assertEquals(listOf("1", "3", "20", "100"), lib.sections[0].videos.map { it.title })
    }

    @Test fun sectionsAreInNaturalOrderToo() {
        val lib = build(file("Movies/Krtek/Season 10/", "a.mp4"), file("Movies/Krtek/Season 2/", "a.mp4"), file("Movies/krtek/Season 2/", "a.mp4"))
        assertEquals(listOf("Krtek/Season 2", "krtek/Season 2", "Krtek/Season 10"), lib.sections.map { it.name })
    }

    @Test fun sortingIgnoresCase() {
        val lib = build(file("Movies/", "banana.mp4"), file("Movies/", "Apple.mp4"), file("Movies/", "cherry.mp4"))
        assertEquals(listOf("Apple", "banana", "cherry"), lib.sections[0].videos.map { it.title })
    }

    @Test fun positionsAndUnplayableAreCarried() {
        val a = file("Movies/", "a.mp4")
        val b = file("Movies/", "b.mp4")
        val c = file("Movies/", "c.mp4")
        val lib = build(a, b, c, positions = mapOf(a.id to 5000L), unplayable = setOf(b.id))
        val byTitle = lib.sections[0].videos.associateBy { it.title }
        assertEquals(5000L, byTitle.getValue("a").positionMs)
        assertEquals(0L, byTitle.getValue("b").positionMs)
        assertTrue(byTitle.getValue("a").playable)
        assertFalse(byTitle.getValue("b").playable)
        assertTrue(byTitle.getValue("c").playable)
    }

    @Test fun fileThatIsNotPlayableStaysNotPlayable() {
        val lib = build(file("Movies/", "a.mp4", durationMs = 0, playable = false))
        assertFalse(lib.sections[0].videos[0].playable)
    }

    @Test fun videoItemCarriesIdAndDuration() {
        val f = file("Movies/Cartoons/", "a.mp4", durationMs = 123_000)
        val item = build(f).sections[0].videos[0]
        assertEquals(f.id, item.id)
        assertEquals(123_000L, item.durationMs)
        assertEquals("Cartoons", item.section)
    }

    @Test fun continueOnlyIfStillPresent() {
        val a = file("Movies/", "a.mp4")
        assertEquals(a.id, build(a, lastVideoId = a.id).continueVideoId)
        assertNull(build(a, lastVideoId = "deadbeefdeadbeef").continueVideoId)
        assertNull(build(a, lastVideoId = null).continueVideoId)
    }

    @Test fun emptyLibrary() {
        val lib = LibraryBuilder.build(emptyList(), emptyMap(), emptySet(), "gone", 3)
        assertTrue(lib.sections.isEmpty()); assertNull(lib.continueVideoId); assertEquals(3, lib.revision)
    }

    @Test fun idIsStableAndPathBased() {
        assertEquals(LibraryBuilder.videoId("Movies/", "a.mp4"), LibraryBuilder.videoId("Movies/", "a.mp4"))
        assertNotEquals(LibraryBuilder.videoId("Movies/", "a.mp4"), LibraryBuilder.videoId("Movies/X/", "a.mp4"))
        assertTrue(Regex("[0-9a-f]{16}").matches(LibraryBuilder.videoId("Movies/", "a.mp4")))
    }
}
