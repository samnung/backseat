// FrameExtractor is marked @UnstableApi in Media3 1.11; its use is kept to this file.
@file:OptIn(UnstableApi::class)

package app.backseat.child.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.frame.FrameExtractor
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Takes a frame with Media3's own extractors and decoders, the same stack that plays the videos. It
 * reads files the platform cannot, such as H.264 with in-band parameter sets (`avc3`).
 *
 * Media3 runs every extraction of the process, one after another, on a single internal sequencer on
 * the main looper. If one never finishes, every later one queues behind it for good, and closing the
 * extractor cannot free it. So calls go through a [StallBreaker]: one video at a time, at most
 * [TIMEOUT_MS] each, and after the first timeout this stage fails at once for the rest of the process.
 *
 * Media3 also builds and releases its internal player whenever no extractor is open. Keeping the
 * previous extractor open until the next one exists, and closing the last one after
 * [IDLE_CLOSE_MS] idle, avoids that churn between back-to-back videos; on the emulator it cut
 * stalls from 4 in 12 test runs to 1 in 12.
 */
internal class Media3Frames(private val context: Context) {

    private val breaker = StallBreaker(TIMEOUT_MS) {
        Log.w(TAG, "Media3 frame extraction stalled; this thumbnail stage is off until the app restarts")
    }

    /** The extractor kept open after the last call; guarded by `this`. */
    private var warm: FrameExtractor? = null
    @Volatile private var idleClose: Job? = null
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The frame at [atMs] of the video at [uri]. Do not recycle it: Media3 may still hold it. */
    suspend fun frame(uri: String, atMs: Long): Bitmap = breaker.call {
        idleClose?.cancel()
        // Built before the previous one is closed, so Media3's shared extractor stays up.
        val extractor = FrameExtractor.Builder(context, MediaItem.fromUri(uri)).build()
        synchronized(this) { warm.also { warm = extractor } }?.close()
        try {
            extractor.getFrame(atMs).await().bitmap
        } finally {
            idleClose = idleScope.launch {
                delay(IDLE_CLOSE_MS)
                synchronized(this@Media3Frames) { warm.also { warm = null } }?.close()
            }
        }
    }

    private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addListener({
            try {
                continuation.resume(get())
            } catch (e: ExecutionException) {
                continuation.resumeWithException(e.cause ?: e)
            } catch (e: java.util.concurrent.CancellationException) {
                // Cancelled inside Media3, not by us: a failure of this video, not a cancellation of the caller.
                continuation.resumeWithException(IOException("frame extraction cancelled by Media3", e))
            }
        }, Runnable::run)
        continuation.invokeOnCancellation { cancel(false) }
    }

    private companion object {
        const val TAG = "Backseat"
        const val TIMEOUT_MS = 10_000L
        const val IDLE_CLOSE_MS = 3_000L
    }
}
