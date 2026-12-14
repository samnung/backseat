package app.backseat.remote.net

import app.backseat.protocol.Codec
import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.bytes
import app.backseat.protocol.secure.SecureSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * The control session over [pipe], after the handshake gave [session]: requests go out sealed, replies
 * come in sealed. Works the same over any pipe.
 *
 * Collecting [messages] is what reads the pipe, so library and thumbnail answers only come while it
 * is collected. A message that does not open ends the link unanswered: something other than the
 * player is talking, or one was lost, and either way nothing after it would open.
 *
 * The player queues only a few library and thumbnail requests and drops the rest, so this asks for one
 * of each at a time and gives up on an answer after [libraryTimeoutMs] or [thumbTimeoutMs].
 */
class SecureLink(
    private val pipe: MessagePipe,
    private val session: SecureSession,
    private val libraryTimeoutMs: Long = 90_000,
    private val thumbTimeoutMs: Long = 5_000,
) : Link {
    private class PendingThumb(val videoId: String) {
        val bytes = CompletableDeferred<ByteArray?>()
    }

    // Sealing numbers the messages, so sealing and sending are one step: a message sealed first must go first.
    private val sending = Mutex()
    private val askingLibrary = Mutex()
    private val askingThumb = Mutex()

    // Each is written only by the one caller holding its asking lock, and read by the reader of the pipe.
    @Volatile private var pendingLibrary: CompletableDeferred<LibraryResponse?>? = null
    @Volatile private var pendingThumb: PendingThumb? = null
    @Volatile private var ended = false

    // The session opens messages in order, from one reader: a second collector would race the first.
    // Taken by the first collection and never given back; tryLock is the atomic test-and-set.
    private val collected = Mutex()

    /**
     * States and errors; library and thumbnail replies go to [library] and [thumb]. Collected once: a
     * second collection throws [IllegalStateException] and leaves the first one running.
     */
    override val messages: Flow<Reply> = flow {
        check(collected.tryLock()) { "the messages of a link are collected once" }
        try {
            // A close, with or without an error, ends the loop; only cancellation throws.
            while (true) {
                val sealed = pipe.incoming.receiveCatching().getOrNull() ?: break
                val plain = session.open(sealed) ?: break
                when (val reply = Codec.decodeReply(plain)) {
                    null -> Unit // a reply of a later version: ignored
                    is Reply.State -> emit(reply)
                    is Reply.Error -> {
                        // Requests are small: too large is the library, too large to send.
                        if (reply.code == Reply.Error.TOO_LARGE) pendingLibrary?.complete(null)
                        emit(reply)
                    }
                    // Replies carry no id, so a late one (after its request gave up) goes to the next request.
                    // It is still the player's library; at worst a newer one is asked for again later.
                    is Reply.Library -> pendingLibrary?.complete(reply.library)
                    // An answer for another video is a late one to a request that gave up: not this caller's.
                    is Reply.Thumb -> pendingThumb?.takeIf { it.videoId == reply.videoId }?.bytes?.complete(reply.bytes())
                }
            }
        } finally {
            end()
        }
    }

    /** Does nothing once the link has ended. */
    override suspend fun send(command: Command) {
        request(Request.Cmd(command))
    }

    /**
     * Null when the player answers `too_large`, after [libraryTimeoutMs], or when the link ends. A late
     * answer to an earlier request that gave up may answer this one: it is the same library, or a
     * `too_large` that would hold for this one too.
     */
    override suspend fun library(): LibraryResponse? = askingLibrary.withLock {
        val reply = CompletableDeferred<LibraryResponse?>()
        pendingLibrary = reply
        try {
            // Checked after the request is visible to the reader, which ends the link before it clears it.
            if (ended || !request(Request.GetLibrary)) return@withLock null
            withTimeoutOrNull(libraryTimeoutMs) { reply.await() }
        } finally {
            pendingLibrary = null
        }
    }

    /** Null when the video has no picture, after [thumbTimeoutMs], or when the link ends. */
    override suspend fun thumb(videoId: String): ByteArray? = askingThumb.withLock {
        val reply = PendingThumb(videoId)
        pendingThumb = reply
        try {
            if (ended || !request(Request.GetThumb(videoId))) return@withLock null
            withTimeoutOrNull(thumbTimeoutMs) { reply.bytes.await() }
        } finally {
            pendingThumb = null
        }
    }

    private fun end() {
        ended = true
        pipe.close()
        pendingLibrary?.complete(null)
        pendingThumb?.bytes?.complete(null)
    }

    /** False when it could not be sent. */
    private suspend fun request(request: Request): Boolean = sending.withLock {
        try {
            pipe.send(session.seal(Codec.encode(request)))
        } catch (e: Throwable) {
            // Sealed but maybe not sent, whether cancelled or failed: every later message would be
            // numbered past it and fail at the player. End the link rather than leave it like that.
            end()
            throw e
        }
    }
}
