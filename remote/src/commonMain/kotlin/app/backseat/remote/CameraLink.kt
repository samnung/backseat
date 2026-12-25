package app.backseat.remote

import app.backseat.remote.net.Connector
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The camera picture, on its own `/v3/camera` socket beside the control link. Whatever this socket does
 * (fails to open, errors, closes, goes quiet) changes only [frame]: never the status, never the control
 * socket, never a command.
 *
 * [follow] keeps the camera of the target it is given open while that target is non-null, with the
 * target's pairing: no pairing, no camera socket. See [keepOpen] for how it is reopened.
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
    suspend fun follow(targets: Flow<WifiTarget?>) {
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

    private suspend fun watch(target: WifiTarget): Unit = coroutineScope {
        var expiry: Job? = null
        val onFrame = { bytes: ByteArray ->
            _frame.value = bytes
            expiry?.cancel()
            expiry = launch {
                delay(silenceMs)
                _frame.value = null
            }
        }
        keepOpen(silenceMs, open = { connector.camera(target.host, target.pairing) }, onMessage = onFrame)
    }
}
