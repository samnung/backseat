package app.backseat.remote

import app.backseat.protocol.secure.Pairing
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Where the camera and the sound are: the host of the Wi-Fi link in use, and the pairing that link was opened with. */
internal data class WifiTarget(val host: String, val pairing: Pairing)

/**
 * Keeps one socket beside the control link open, whatever happens to it, until cancelled: a socket that
 * fails or closes (the handshake included), or delivers nothing for [silenceMs], is reopened 1 s later,
 * and every 2 s after that while none delivers. Throws nothing but cancellation.
 */
internal suspend fun keepOpen(silenceMs: Long, open: () -> Flow<ByteArray>, onMessage: (ByteArray) -> Unit): Nothing {
    var failedInARow = 0
    while (true) {
        if (serveOnce(silenceMs, open, onMessage)) failedInARow = 0
        delay(if (failedInARow++ == 0) FIRST_RETRY_MS else RETRY_MS)
    }
}

/** One socket's life. True when it delivered a message. */
private suspend fun serveOnce(silenceMs: Long, open: () -> Flow<ByteArray>, onMessage: (ByteArray) -> Unit): Boolean {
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
                open().collect { bytes ->
                    delivered = true
                    onMessage(bytes)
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

private const val FIRST_RETRY_MS = 1_000L
private const val RETRY_MS = 2_000L
