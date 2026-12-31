package app.backseat.remote

import app.backseat.remote.pairing.SecretStore
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * The desktop runner's secret, in a plain file at [path]: it is a development tool. The file is
 * readable by its owner only where the file system has permissions, and replaced whole, so a crash
 * mid-write leaves the old value or the new one, never half of one.
 */
class FileSecretStore(private val path: Path) : SecretStore {
    @Synchronized
    override fun read(): String? = try {
        if (Files.exists(path)) Files.readString(path) else null
    } catch (e: IOException) {
        warn("read", e)
        null
    }

    @Synchronized
    override fun write(value: String?) {
        try {
            if (value == null) {
                Files.deleteIfExists(path)
                return
            }
            val dir = path.toAbsolutePath().parent
            Files.createDirectories(dir)
            val temp = if ("posix" in dir.fileSystem.supportedFileAttributeViews()) {
                Files.createTempFile(dir, ".secret", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } else {
                Files.createTempFile(dir, ".secret", ".tmp")
            }
            try {
                Files.writeString(temp, value)
                try {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        } catch (e: IOException) {
            warn("write", e)
        }
    }

    // The file's name and the failure's class only: never the value.
    private fun warn(action: String, e: IOException) {
        System.err.println("secret store: could not $action $path: ${e.javaClass.simpleName}")
    }
}
