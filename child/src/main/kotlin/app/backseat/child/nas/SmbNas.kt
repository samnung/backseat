package app.backseat.child.nas

import app.backseat.child.library.OpenVideo
import app.backseat.protocol.NasProblem
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.SMB2GuestSigningRequiredException
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** A NAS that speaks SMB 2.1 or newer, every message signed, and encrypted where the NAS can (SMB 3); neither for a guest, who has no password to do it with. Reads only. The address may end in `:port`. */
class SmbNas(private val sockets: () -> SocketFactory = { SocketFactory.getDefault() }) : Nas {

    override fun connect(account: NasAccount, expected: String?): NasSession {
        if (account.user.isNotEmpty()) return connect(account, AuthenticationContext(account.user, account.password.toCharArray(), null), expected)
        // An open NAS takes a stranger as its guest, or only somebody who gives no name at all.
        return try {
            connect(account, AuthenticationContext.guest(), expected)
        } catch (e: NasException) {
            if (e.problem != NasProblem.Refused) throw e
            connect(account, AuthenticationContext.anonymous(), expected)
        }
    }

    private fun connect(account: NasAccount, login: AuthenticationContext, expected: String?): NasSession = told {
        val open = account.password.isEmpty()
        val client = SMBClient(
            SmbConfig.builder()
                // For SMB 3 the library makes keys from the password's, and falls over where nobody gave a name.
                .withDialects(if (login.isAnonymous) listOf(SMB2Dialect.SMB_2_1) else DIALECTS)
                .withSigningRequired(!open) // a guest has no key to sign with
                .withEncryptData(!login.isAnonymous) // where the server can; one that insists on it refuses a client that does not offer it
                .withSocketFactory(sockets())
                .withBufferSize(BUFFER_BYTES)
                .withTimeout(TIMEOUT_S, TimeUnit.SECONDS)
                .withSoTimeout(TIMEOUT_S, TimeUnit.SECONDS)
                .build(),
        )
        try {
            val (host, port) = hostAndPort(account.address)
            val connection = client.connect(host, port)
            val id = connection.connectionContext.server.serverGUID.toString()
            // Before the sign-in: its proof of the password is not for a stranger at the same address.
            if (expected != null && expected != id) throw NasException(NasProblem.Another)
            val session = connection.authenticate(login)
            // A NAS may let an unknown user in as a guest; that is not the sign-in the parent typed. (With
            // signing required the library mostly refuses a guest itself.)
            if (!open && (session.isGuest || session.isAnonymous)) throw NasException(NasProblem.Refused, "let in as a guest only")
            val share = session.connectShare(account.share) as? DiskShare ?: throw NasException(NasProblem.NoFolder)
            Session(client, share, id)
        } catch (e: Throwable) {
            client.quietly { close() }
            throw e
        }
    }

    private class Session(private val client: SMBClient, private val share: DiskShare, override val serverId: String) : NasSession {
        override fun list(path: String): List<NasEntry> = told {
            share.list(path.smb()).filter { it.fileName != "." && it.fileName != ".." }.map {
                val folder = it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
                NasEntry(it.fileName, folder, it.endOfFile, it.lastWriteTime.windowsTimeStamp)
            }
        }

        override fun entry(path: String): NasEntry? = told {
            if (!share.fileExists(path.smb())) return@told null
            val about = share.getFileInformation(path.smb())
            NasEntry(path.substringAfterLast('/'), about.standardInformation.isDirectory, about.standardInformation.endOfFile, about.basicInformation.lastWriteTime.windowsTimeStamp)
        }

        override fun open(path: String): OpenVideo = told {
            val file = share.openFile(path.smb(), EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            object : OpenVideo {
                override fun read(from: Long, max: Int): ByteArray = told {
                    val buffer = ByteArray(max)
                    var got = 0
                    while (got < max) {
                        val more = file.read(buffer, from + got, got, max - got)
                        if (more <= 0) break
                        got += more
                    }
                    if (got == max) buffer else buffer.copyOf(got)
                }

                override fun close() = file.quietly { close() }
            }
        }

        override fun close() {
            client.quietly { close() } // and with it the connection, the session and the share
        }

        private fun String.smb() = replace('/', '\\')
    }

    private companion object {
        val DIALECTS = listOf(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0, SMB2Dialect.SMB_2_1)
        const val PORT = 445
        const val BUFFER_BYTES = 1024 * 1024
        const val TIMEOUT_S = 20L

        fun hostAndPort(address: String): Pair<String, Int> {
            val port = address.substringAfterLast(':', "").toIntOrNull()
            // More than one colon is an IPv6 address.
            return if (port != null && address.count { it == ':' } == 1) address.substringBeforeLast(':') to port else address to PORT
        }

        inline fun <T> T.quietly(work: T.() -> Unit) = try {
            work()
        } catch (_: Exception) {
        }

        /** The library throws all kinds of things, unchecked ones too. */
        inline fun <T> told(work: () -> T): T = try {
            work()
        } catch (e: NasException) {
            throw e
        } catch (e: Exception) {
            val causes = generateSequence<Throwable>(e) { it.cause }.take(8).toList()
            val status = causes.filterIsInstance<SMBApiException>().firstOrNull()?.status
            val problem = when {
                status in REFUSED || causes.any { it is SMB2GuestSigningRequiredException } -> NasProblem.Refused
                status in NOT_THERE -> NasProblem.NoFolder
                status == null && causes.any { it is ConnectException || it is UnknownHostException || it is NoRouteToHostException || it is SocketTimeoutException } -> NasProblem.NotFound
                else -> NasProblem.Trouble
            }
            // Not the library's message: it may name the user.
            throw NasException(problem, "${problem.name} $status ${causes.last().javaClass.simpleName}", e)
        }

        val REFUSED = setOf(
            NtStatus.STATUS_LOGON_FAILURE, NtStatus.STATUS_ACCESS_DENIED, NtStatus.STATUS_PASSWORD_EXPIRED,
            NtStatus.STATUS_ACCOUNT_DISABLED, NtStatus.STATUS_LOGON_TYPE_NOT_GRANTED,
        )
        val NOT_THERE = setOf(
            NtStatus.STATUS_BAD_NETWORK_NAME, NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND,
            NtStatus.STATUS_OBJECT_NAME_INVALID, NtStatus.STATUS_NOT_A_DIRECTORY,
        )
    }
}
