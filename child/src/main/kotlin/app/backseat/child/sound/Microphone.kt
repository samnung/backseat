package app.backseat.child.sound

import app.backseat.protocol.SoundFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.yield

/** One recording under way. */
interface Recording : AutoCloseable {
    /** The next piece, or null for one Android handed over silenced; may block for its length. Throws when the recording is broken. */
    suspend fun read(): ByteArray?
}

/**
 * One recording for everybody who listens: [open]ed on [dispatcher] when the first one comes, closed
 * when the last one leaves. A recording that cannot be opened (the microphone is taken) or breaks is
 * tried again every [RETRY_MS] for as long as somebody listens.
 *
 * A piece Android silenced (the microphone switched off in quick settings, another app recording) is
 * not passed on: the remote then notices that it hears nothing, instead of playing a silence that
 * sounds like a sleeping child.
 */
class Microphone(
    private val open: () -> Recording,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    private val log: (String) -> Unit = {},
) : SoundFeed {

    override val chunks: Flow<ByteArray> = flow { record() }
        .flowOn(dispatcher)
        .buffer(BUFFERED_CHUNKS, BufferOverflow.DROP_OLDEST)
        .shareIn(scope, SharingStarted.WhileSubscribed())

    private val _listenedTo = MutableStateFlow(false)
    /** Whether somebody listens now. */
    val listenedTo: StateFlow<Boolean> = _listenedTo.asStateFlow()

    private suspend fun FlowCollector<ByteArray>.record() {
        _listenedTo.value = true
        try {
            recordForever()
        } finally {
            _listenedTo.value = false
        }
    }

    private suspend fun FlowCollector<ByteArray>.recordForever() {
        while (true) {
            try {
                open().use { recording ->
                    while (true) {
                        // Reading blocks. Without this nothing here would ever suspend, and shareIn, which starts
                        // this in the coroutine that is to stop it, would never hear that the last listener left.
                        yield()
                        recording.read()?.let { emit(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("microphone: $e")
            }
            delay(RETRY_MS)
        }
    }

    private companion object {
        const val RETRY_MS = 2_000L

        /** One second: what a slow listener may be behind before it misses something. */
        const val BUFFERED_CHUNKS = 1_000 / SoundFormat.CHUNK_MS
    }
}
