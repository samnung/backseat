package app.backseat.child.nas

import app.backseat.child.library.OpenVideo
import app.backseat.protocol.NasProblem
import kotlinx.serialization.Serializable
import java.io.Closeable
import java.io.IOException

/** Without a user and a password: a NAS open to everybody. */
@Serializable
data class NasAccount(val address: String, val share: String, val user: String, val password: String) {
    override fun toString() = "NasAccount($address)" // never the password in a log
}

/** What is in a folder. [changed] is only ever compared with itself. */
data class NasEntry(val name: String, val folder: Boolean, val bytes: Long = 0, val changed: Long = 0)

/** Its message is safe to log. */
class NasException(val problem: NasProblem, message: String = problem.name, cause: Throwable? = null) : IOException(message, cause)

interface Nas {
    /**
     * Signs in. With [expected], only to a server that says it is that one, asked before the sign-in is
     * sent. Blocks; throws [NasException].
     */
    fun connect(account: NasAccount, expected: String?): NasSession
}

/** Signed in to a shared folder. Paths are below it, with `/`. The calls block and throw [IOException]. */
interface NasSession : Closeable {
    val serverId: String
    fun list(path: String): List<NasEntry>
    fun entry(path: String): NasEntry?
    fun open(path: String): OpenVideo
}
