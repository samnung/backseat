// FrameExtractor is marked @UnstableApi in Media3 1.11; its use is kept to this file.
@file:OptIn(UnstableApi::class)

package app.carapp.child.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.frame.FrameExtractor
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Takes a frame with Media3's own extractors and decoders, the same stack that plays the videos. It
 * reads files the platform cannot, such as H.264 with in-band parameter sets (`avc3`).
 *
 * One video at a time (each extraction runs a decoder), on one thread of its own, and never longer
 * than [TIMEOUT_MS]; the extractor is always closed, also on timeout and cancellation.
 */
internal class Media3Frames(private val context: Context) {

    // One worker thread, which ends when idle; every call on an extractor happens on it.
    private val thread = ThreadPoolExecutor(0, 1, 60, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "carapp-frames") }
        .asCoroutineDispatcher()
    private val oneAtATime = Mutex()

    /** The frame at [atMs] of the video at [uri]; throws if there is none within [TIMEOUT_MS]. */
    suspend fun frame(uri: String, atMs: Long): Bitmap = oneAtATime.withLock {
        withContext(thread) {
            val extractor = FrameExtractor.Builder(context, MediaItem.fromUri(uri)).build()
            try {
                // A timeout is an ordinary failure of this stage, not a cancellation of the caller.
                withTimeoutOrNull(TIMEOUT_MS) { extractor.getFrame(atMs).await().bitmap }
                    ?: throw IOException("no frame within $TIMEOUT_MS ms")
            } finally {
                extractor.close()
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
                continuation.cancel(e)
            }
        }, Runnable::run)
        continuation.invokeOnCancellation { cancel(false) }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
