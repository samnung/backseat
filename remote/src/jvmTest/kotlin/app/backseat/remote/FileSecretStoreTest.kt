package app.backseat.remote

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class FileSecretStoreTest {
    private val dir: Path = createTempDirectory("secret-store")
    private val file: Path = dir.resolve("pairing.json")

    @AfterTest fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test fun whatIsWrittenIsReadByANewInstance() {
        FileSecretStore(file).write("""{"player":"a"}""")
        FileSecretStore(file).write("""{"player":"b"}""") // replaces

        assertEquals("""{"player":"b"}""", FileSecretStore(file).read())
        assertEquals(listOf(file), dir.listDirectoryEntries()) // no temporary file left behind
        if ("posix" in file.fileSystem.supportedFileAttributeViews()) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        }
    }

    @Test fun writingNullRemovesTheFile() {
        val store = FileSecretStore(file)
        store.write("secret")

        store.write(null)

        assertFalse(file.exists())
        assertNull(store.read())
    }

    @Test fun aMissingFileIsNull() {
        assertNull(FileSecretStore(file).read())
        assertNull(FileSecretStore(dir.resolve("no/such/dir/pairing.json")).read())
    }
}
