package app.backseat.remote

import app.backseat.protocol.secure.Pairing
import app.backseat.remote.net.Connector
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Whose camera to watch: the host of the Wi-Fi link in use, and the pairing that link was opened with. */
internal data class CameraTarget(val host: String, val pairing: Pairing)

/**
 * The camera picture, on its own `/v3/camera` socket beside the control link. Whatever this socket does
 * (fails to open, errors, closes, goes quiet) changes only [frame]: never the status, never the control
 * socket, never a command.
 *
 * [follow] keeps the camera of the target it is given open while that target is non-null, with the
 * target's pairing: no pairing, no camera socket. A socket that fails or closes (the handshake
 * included) is reopened 1 s later, and every 2 s after that while none delivers a frame.
 *
 * [frame] is the newest JPEG as it came, or `null`: when there is no target, before the first frame, and
 * when no frame has arrived for [silenceMs] (a frozen picture would look like a child lying still). A
 * socket that delivers nothing for [silenceMs] is closed and reopened as above.
 *
 * Runs on the view model's one thread, like everything there.
 */
internal class CameraLink(
    private val connector: Connector,
    private val silenceMs: Long = 3_000,
) {
    private val _frame = MutableStateFlow<ByteArray?>(null)
    val frame: StateFlow<ByteArray?> = _frame.asStateFlow()

    /** Follows [targets] until cancelled. Throws nothing but cancellation. */
    suspend fun follow(targets: Flow<CameraTarget?>) {
        try {
            targets.distinctUntilChanged().collectLatest { target ->
                _frame.value = null
                if (target != null) watch(target)
            }
        } finally {
            _frame.value = null
        }
    }

    /** The picture goes at once (for `stop()`), not only when the cancelled [follow] gets to run. */
    fun clear() {
        _frame.value = null
    }

    private suspend fun watch(target: CameraTarget) = coroutineScope {
        var expiry: Job? = null
        val onFrame = { bytes: ByteArray ->
            _frame.value = bytes
            expiry?.cancel()
            expiry = launch {
                delay(silenceMs)
                _frame.value = null
            }
        }
        var failedInARow = 0
        while (true) {
            if (serve(target, onFrame)) failedInARow = 0
            delay(if (failedInARow++ == 0) FIRST_RETRY_MS else RETRY_MS)
        }
    }

    /** One socket's life. True when it delivered a frame. Throws nothing but cancellation. */
    private suspend fun serve(target: CameraTarget, onFrame: (ByteArray) -> Unit): Boolean {
        var delivered = false
        try {
            coroutineScope {
                var watchdog: Job? = null
                lateinit var reader: Job
                fun arm() {
                    watchdog?.cancel()
                    watchdog = launch {
                        delay(silenceMs)
                        reader.cancel() // closes the socket
                    }
                }
                reader = launch {
                    connector.camera(target.host, target.pairing).collect { bytes ->
                        delivered = true
                        onFrame(bytes)
                        arm()
                    }
                }
                arm() // a socket that never delivers (or never opens) is given up too
                reader.join()
                watchdog?.cancel()
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Could not open, or broke: one more failure, retried.
        }
        return delivered
    }

    private companion object {
        const val FIRST_RETRY_MS = 1_000L
        const val RETRY_MS = 2_000L
    }
}
