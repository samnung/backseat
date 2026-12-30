package app.backseat.child.nas

import app.backseat.protocol.NasProblem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * Against a real server, so it runs only when there is one: `BACKSEAT_TEST_NAS=host:port|share|user|password|folder`,
 * where the folder on this computer is what the server shares. `BACKSEAT_TEST_NAS_GUEST=host:port` is one that lets
 * strangers in as guests, and `BACKSEAT_TEST_NAS_NAMELESS=host:port` one that lets in only those who give no name;
 * both share the same folder under the same name.
 */
class SmbNasTest {
    private val told = System.getenv("BACKSEAT_TEST_NAS")?.split('|')
    private val account by lazy { told!!.let { NasAccount(it[0], it[1], it[2], it[3]) } }
    private val shared by lazy { File(told!![4]) }
    private val nas = SmbNas()

    @Before fun onlyWithAServer() = assumeTrue(told != null)

    private fun problemOf(work: () -> Unit): NasProblem? = try {
        work()
        null
    } catch (e: NasException) {
        assertFalse("the user is not named", account.user in e.message!!)
        e.problem
    }

    @Test fun showsEveryFileAsItIsThere() = nas.connect(account, null).use { session ->
        val files = shared.walkTopDown().filter { it.isFile && !it.name.startsWith('.') }.toList()
        assertTrue(files.size > 3 && files.any { it.path.any { c -> c.code > 127 } })
        for (file in files) {
            val path = java.text.Normalizer.normalize(file.relativeTo(shared).path, java.text.Normalizer.Form.NFC)
            val entry = session.entry(path)!!
            assertEquals(file.length(), entry.bytes)
            assertEquals(entry, session.list(path.substringBeforeLast('/', "")).single { it.name == entry.name })
        }
    }

    @Test fun readsFromAnywhereToTheEnd() = nas.connect(account, null).use { session ->
        val file = shared.walkTopDown().filter { it.extension == "mp4" && it.length() in 1_000_001..20_000_000 }.first()
        val path = java.text.Normalizer.normalize(file.relativeTo(shared).path, java.text.Normalizer.Form.NFC)
        session.open(path).use { video ->
            val sum = MessageDigest.getInstance("SHA-256")
            var at = 0L
            while (true) { val piece = video.read(at, 700_001); if (piece.isEmpty()) break; sum.update(piece); at += piece.size }
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(file.readBytes()), sum.digest())
            assertEquals(10, video.read(file.length() - 10, 1024 * 1024).size)
            assertEquals(0, video.read(file.length() + 5, 10).size)
        }
    }

    @Test fun tellsWhatIsWrong() {
        assertEquals(NasProblem.Refused, problemOf { nas.connect(account.copy(password = "no"), null) })
        assertEquals(NasProblem.Refused, problemOf { nas.connect(account.copy(user = "nobody-here"), null) })
        assertEquals(NasProblem.NoFolder, problemOf { nas.connect(account.copy(share = "nothing"), null) })
        assertEquals(NasProblem.NotFound, problemOf { nas.connect(account.copy(address = "127.0.0.1:9"), null) })
        assertEquals(NasProblem.NotFound, problemOf { nas.connect(account.copy(address = "no-such-nas.invalid"), null) })
        nas.connect(account, null).use {
            assertEquals(NasProblem.NoFolder, problemOf { it.list("nothing here") })
            assertNull(it.entry("nothing.mp4"))
        }
    }

    @Test fun signsInOnlyToTheOneExpected() {
        val id = nas.connect(account, null).use { it.serverId }
        nas.connect(account, id).close()
        assertEquals(NasProblem.Another, problemOf { nas.connect(account.copy(password = "no"), "another") })
    }

    @Test fun aGuestIsNotSignedIn() {
        val guest = System.getenv("BACKSEAT_TEST_NAS_GUEST")
        assumeTrue(guest != null)
        assertEquals(NasProblem.Refused, problemOf { nas.connect(account.copy(address = guest!!, user = "nobody-here"), null).close() })
    }

    @Test fun withoutAPasswordAnOpenNasLetsItIn() {
        val open = listOfNotNull(System.getenv("BACKSEAT_TEST_NAS_GUEST"), System.getenv("BACKSEAT_TEST_NAS_NAMELESS"))
        assumeTrue(open.isNotEmpty())
        val file = shared.walkTopDown().filter { it.isFile && it.extension == "mp4" && it.path.all { c -> c.code < 128 } }.first()
        for (address in open) nas.connect(NasAccount(address, account.share, "", ""), null).use { session ->
            val path = file.relativeTo(shared).path
            assertEquals(address, file.length(), session.entry(path)!!.bytes)
            session.open(path).use { assertArrayEquals(file.readBytes().copyOf(1000), it.read(0, 1000)) }
            nas.connect(NasAccount(address, account.share, "", ""), session.serverId).close() // known again
        }
    }

    @Test fun withoutAPasswordAClosedNasRefuses() {
        assertEquals(NasProblem.Refused, problemOfOpen { nas.connect(account.copy(user = "", password = ""), null).close() })
        assertEquals(NasProblem.Refused, problemOf { nas.connect(account.copy(password = ""), null).close() })
    }

    private fun problemOfOpen(work: () -> Unit): NasProblem? = try { work(); null } catch (e: NasException) { e.problem }
}
