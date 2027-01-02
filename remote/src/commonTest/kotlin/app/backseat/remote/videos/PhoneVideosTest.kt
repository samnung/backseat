package app.backseat.remote.videos

import app.backseat.protocol.FileEntry
import app.backseat.protocol.secure.SystemCrypto
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhoneVideosTest {
    private fun TestScope.fixture() = PhoneFixture(StandardTestDispatcher(testScheduler))
    private fun entry(folder: String, name: String, bytes: ByteArray) = FileEntry("id", markOf(bytes), folder, name, bytes.size.toLong())
    private fun sum(bytes: ByteArray) = SystemCrypto.sha256(bytes).toHexString()

    @Test fun listsTheFoldersAsSectionsInOrder() = runTest {
        val f = fixture()
        assertNull(f.phone.videos.value)
        f.put("zoo.mp4", film(1))
        f.put("Cars/Car 10.mp4", film(2))
        f.put("Cars/Car 2.mp4", film(3))
        f.put("Cars/.hidden.mp4", film(4))
        f.put("Old/x.mkv", film(5))
        f.phone.refresh()
        val videos = f.phone.videos.value!!
        assertEquals(listOf("" to "zoo", "Cars" to "Car 2", "Cars" to "Car 10", "Old" to "x"), videos.map { it.folder to it.title })
        assertEquals(markOf(film(2)), videos[2].mark)
        assertEquals(listOf(true, true, true, false), videos.map { it.playable })
    }

    @Test fun foldersAreInNaturalOrderToo() = runTest {
        val f = fixture()
        f.put("Season 10/a.mp4", film(1))
        f.put("Season 2/a.mp4", film(2))
        f.phone.refresh()
        assertEquals(listOf("Season 2", "Season 10"), f.phone.videos.value!!.map { it.folder })
    }

    @Test fun looksAtAFileAgainOnlyWhenItChanged() = runTest {
        val f = fixture()
        f.put("a.mp4", film(1))
        f.put("b.mp4", film(2))
        f.phone.refresh()
        f.phone.refresh()
        assertEquals(2, f.probe.looks)
        f.put("a.mp4", film(3, size = 10))
        f.phone.refresh()
        assertEquals(3, f.probe.looks)
        assertEquals(markOf(film(3, size = 10)), f.phone.videos.value!!.first().mark)
    }

    @Test fun aLargeFilesMarkIsMadeOfItsEnds() = runTest {
        val f = fixture()
        val large = film(1, size = 3_000_000)
        f.put("a.mp4", large)
        f.phone.refresh()
        assertEquals(markOf(large), f.phone.videos.value!!.single().mark)
    }

    @Test fun aCopyShowsOnlyOnceWholeAndRight() = runTest {
        val f = fixture()
        val bytes = film(1)
        val entry = entry("Cars/Big", "a.mp4", bytes)
        f.phone.append(entry.mark) { it(bytes.copyOf(1000)) }
        f.phone.refresh()
        assertEquals(1000, f.phone.copied(entry.mark))
        assertTrue(f.phone.videos.value!!.isEmpty())
        f.phone.append(entry.mark) { add -> add(bytes.copyOfRange(1000, bytes.size)) }
        assertTrue(f.phone.finish(entry, sum(bytes)))
        assertEquals("Cars/Big", f.phone.videos.value!!.single().folder)
        assertContentEquals(bytes, f.read("Cars/Big/a.mp4"))
        assertEquals(0, f.partsLeft())
    }

    @Test fun aWrongCopyIsThrownAway() = runTest {
        val f = fixture()
        val entry = entry("", "a.mp4", film(1))
        f.phone.append(entry.mark) { it(film(2)) }
        assertFalse(f.phone.finish(entry, sum(film(1))))
        assertEquals(0, f.phone.copied(entry.mark))
        f.phone.refresh()
        assertTrue(f.phone.videos.value!!.isEmpty())
    }

    @Test fun aTakenNameGetsANumber() = runTest {
        val f = fixture()
        f.put("a.mp4", film(1))
        for (seed in 2..3) {
            val entry = entry("", "a.mp4", film(seed))
            f.phone.append(entry.mark) { it(film(seed)) }
            assertTrue(f.phone.finish(entry, sum(film(seed))))
        }
        assertEquals(setOf("a.mp4", "a (2).mp4", "a (3).mp4"), f.paths())
        assertContentEquals(film(1), f.read("a.mp4"))
    }

    @Test fun aPickedVideoIsTakenInOnceUnderASafeName() = runTest {
        val f = fixture()
        fun picked(bytes: ByteArray): String = "/tmp/picked.mp4".also { path ->
            f.fs.createDirectories("/tmp".toPath())
            f.fs.write(path.toPath()) { write(bytes) }
        }
        assertTrue(f.phone.take(picked(film(1)), "../Beach / day.mp4"))
        assertEquals(setOf("-Beach - day.mp4"), f.paths())
        assertTrue(f.phone.take(picked(film(1)), "again.mp4")) // here already, whatever it is called
        assertTrue(f.phone.take(picked(film(2)), "-Beach - day.mp4"))
        assertEquals(setOf("-Beach - day.mp4", "-Beach - day (2).mp4"), f.paths())
        assertFalse(f.phone.take(picked(ByteArray(0)), "empty.mp4"))
        assertFalse(f.phone.take(picked(film(3)), "   "))
        assertFalse(f.phone.take("/tmp/none.mp4", "none.mp4"))
        assertFalse(f.fs.exists("/tmp/picked.mp4".toPath()))
        assertEquals(2, f.phone.videos.value!!.size)
    }

    @Test fun deletingAndDroppingOldCopies() = runTest {
        val f = fixture()
        f.put("a.mp4", film(1))
        f.phone.refresh()
        f.phone.delete(f.phone.videos.value!!.single())
        assertTrue(f.phone.videos.value!!.isEmpty())
        val kept = markOf(film(2))
        f.phone.append(kept) { it(film(2)) }
        f.phone.append(markOf(film(3))) { it(film(3)) }
        f.phone.discardOthers(setOf(kept))
        assertEquals(1, f.partsLeft())
        assertEquals(300_000, f.phone.copied(kept))
        assertTrue(f.fs.exists("/docs/Movies".toPath()))
    }
}
