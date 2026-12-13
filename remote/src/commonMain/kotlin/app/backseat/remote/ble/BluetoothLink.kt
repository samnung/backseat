package app.backseat.remote.ble

import app.backseat.protocol.BleCodec
import app.backseat.protocol.BleFraming
import app.backseat.protocol.BleReply
import app.backseat.protocol.BleRequest
import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.Reply
import app.backseat.remote.net.Link
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A subscribed Bluetooth connection to the player, as a [Link]: [messages] are the player's `State`s
 * (and errors), [send] writes a command. [library] asks for the library and waits for its reply.
 *
 * Every request goes out whole, one fragment after the other, each written with response, one request
 * at a time. A fragment that cannot be written ends the connection rather than leaving a message half
 * sent (the framing cannot give up on a message part-way, see `BleFraming.Assembler`); [messages] then
 * completes, as a closed socket's do.
 *
 * The player saying `not_paired` (a parent pressed "Forget Bluetooth remotes"), or refusing a write
 * for authorization, calls [onForgotten] and ends the connection.
 *
 * [activity] ticks on every fragment that arrives: a large reply (the library) takes many seconds and
 * holds back the player's states meanwhile, so liveness is judged by fragments, not by messages.
 *
 * Runs on the view model's thread, like the [BleConnection] under it.
 */
class BluetoothLink internal constructor(
    private val connection: BleConnection,
    private val onForgotten: () -> Unit,
    private val writeTimeoutMs: Long = WRITE_TIMEOUT_MS,
    private val libraryTimeoutMs: Long = LIBRARY_TIMEOUT_MS,
) : Link {
    val peripheral: String get() = connection.peripheral

    private val sending = Mutex()
    private val asking = Mutex()
    private var pendingLibrary: CompletableDeferred<LibraryResponse?>? = null
    private var closed = false

    private val _activity = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** One item per fragment received (conflated). */
    val activity: Flow<Unit> = _activity.asSharedFlow()

    override val messages: Flow<Reply> = flow {
        val assembler = BleFraming.Assembler()
        try {
            for (fragment in connection.notifications) {
                _activity.tryEmit(Unit)
                val bytes = assembler.accept(fragment) ?: continue
                when (val reply = BleCodec.decodeReply(bytes)) {
                    null -> Unit // not for this version of the remote: ignored, as unknown frames are over Wi-Fi
                    is BleReply.State -> emit(Reply.State(reply.state))
                    is BleReply.Library -> pendingLibrary?.complete(reply.library)
                    is BleReply.Error -> when (reply.code) {
                        BleReply.Error.NOT_PAIRED -> {
                            onForgotten()
                            return@flow
                        }
                        BleReply.Error.TOO_LARGE -> {
                            // Our requests are tiny: this is the library, too large for Bluetooth.
                            pendingLibrary?.complete(null)
                            emit(Reply.Error(reply.code))
                        }
                        else -> emit(Reply.Error(reply.code))
                    }
                }
            }
        } finally {
            close()
        }
    }

    /** Does nothing once the connection has ended. */
    override suspend fun send(command: Command) {
        request(BleRequest.Cmd(command))
    }

    /**
     * Asks for the library; null when the request could not be written, the player answered
     * `too_large`, or no answer came within [libraryTimeoutMs]. One request at a time. Only answered
     * while [messages] is being collected.
     */
    override suspend fun library(): LibraryResponse? = asking.withLock {
        val reply = CompletableDeferred<LibraryResponse?>()
        pendingLibrary = reply
        try {
            if (!request(BleRequest.GetLibrary)) return@withLock null
            withTimeoutOrNull(libraryTimeoutMs) { reply.await() }
        } finally {
            if (pendingLibrary === reply) pendingLibrary = null
        }
    }

    /** No pictures over Bluetooth. */
    override suspend fun thumb(videoId: String): ByteArray? = null

    /** Ends the connection (and with it [messages]). */
    fun close() {
        if (closed) return
        closed = true
        pendingLibrary?.complete(null)
        connection.disconnect()
    }

    /** Writes [request] whole; false (and the connection ended) if any fragment could not be written. */
    private suspend fun request(request: BleRequest): Boolean = sending.withLock {
        if (closed) return@withLock false
        val size = connection.maxFragment.coerceIn(MIN_FRAGMENT, MAX_FRAGMENT)
        for (fragment in BleFraming.split(BleCodec.encode(request), size)) {
            val written = try {
                withTimeoutOrNull(writeTimeoutMs) { connection.write(fragment) } != null
            } catch (e: CancellationException) {
                // Cancelled part-way: the rest of this message will never follow, so neither may another.
                close()
                throw e
            } catch (e: BleException) {
                if (e.failure != BleFailure.Failed) onForgotten()
                false
            }
            if (!written || closed) {
                close()
                return@withLock false
            }
        }
        true
    }

    internal companion object {
        const val WRITE_TIMEOUT_MS = 5_000L

        /** A library near the 128 KiB limit takes about a minute at a few KB/s. */
        const val LIBRARY_TIMEOUT_MS = 90_000L
        const val MIN_FRAGMENT = 20
        const val MAX_FRAGMENT = 512
    }
}
