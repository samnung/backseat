package app.backseat.child.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThumbnailFilesTest {

    @Test fun nameCarriesIdSizeAndTime() =
        assertEquals("87bd9efe69b775c3_368342959_1765119240.jpg", ThumbnailFiles.name("87bd9efe69b775c3", 368_342_959, 1_765_119_240))

    @Test fun aReplacedFileGetsANewName() {
        val before = ThumbnailFiles.name("a1", 100, 10)
        assertNotEquals(before, ThumbnailFiles.name("a1", 101, 10))
        assertNotEquals(before, ThumbnailFiles.name("a1", 100, 11))
    }

    @Test fun videoIdIsReadBack() {
        assertEquals("a1", ThumbnailFiles.videoIdOf(ThumbnailFiles.name("a1", 100, 10)))
        assertNull(ThumbnailFiles.videoIdOf("a1_100_10.jpg.tmp"))
        assertNull(ThumbnailFiles.videoIdOf("notes.txt"))
    }

    @Test fun pruneDropsVideosNoLongerInTheLibraryAndLeftoverTempFiles() {
        val files = listOf("a1_1_1.jpg", "b2_2_2.jpg", "c3_3_3.jpg", "b2_9_9.jpg.tmp", "stray")
        assertEquals(listOf("c3_3_3.jpg", "b2_9_9.jpg.tmp", "stray"), ThumbnailFiles.toPrune(files, setOf("a1", "b2")))
    }

    @Test fun pruneKeepsEverythingStillInTheLibrary() =
        assertEquals(emptyList<String>(), ThumbnailFiles.toPrune(listOf("a1_1_1.jpg"), setOf("a1")))

    @Test fun olderVersionsOfTheSameVideo() {
        val files = listOf("a1_1_1.jpg", "a1_2_2.jpg", "b2_1_1.jpg")
        assertEquals(listOf("a1_1_1.jpg"), ThumbnailFiles.olderVersions(files, "a1_2_2.jpg"))
    }
}
