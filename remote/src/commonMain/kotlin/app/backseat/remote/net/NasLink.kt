package app.backseat.remote.net

import app.backseat.protocol.NasCodec
import app.backseat.protocol.NasReply
import app.backseat.protocol.NasRequest
import app.backseat.protocol.secure.SecureSession
import kotlinx.coroutines.withTimeoutOrNull

/** One `/v3/nas` session, used by one coroutine. After a [NasLinkException] only [close] is left to call. */
interface NasLink {
    suspend fun ask(request: NasRequest): NasReply
    fun close()
}

class NasLinkException(message: String) : Exception(message)

internal class SealedNasLink(private val pipe: MessagePipe, private val session: SecureSession) : NasLink {
    override suspend fun ask(request: NasRequest): NasReply {
        if (!pipe.send(session.seal(NasCodec.encode(request)))) throw NasLinkException("the connection ended")
        val received = withTimeoutOrNull(ANSWER_TIMEOUT_MS) { pipe.incoming.receiveCatching() } ?: throw NasLinkException("no answer")
        val sealed = received.getOrNull() ?: throw NasLinkException("the connection ended")
        val plain = session.open(sealed) ?: throw NasLinkException("a message did not open")
        return NasCodec.decodeReply(plain) ?: throw NasLinkException("not an answer")
    }

    override fun close() = pipe.close()

    private companion object {
        /** The player itself waits up to 20 seconds for a NAS, more than once for a sign-in. */
        const val ANSWER_TIMEOUT_MS = 60_000L
    }
}
