package app.backseat.child.camera

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Counts the remotes watching the camera picture and notices when nobody has: while the camera is on
 * and the count has been zero for [idleMs] without a break, [onIdle] is called once. A watcher joining,
 * or the camera stopping, cancels the countdown; the last watcher leaving, or the camera starting with
 * nobody watching, starts a fresh one.
 *
 * [onWatched] is told `true` when the first watcher joins, whatever the camera does, and `false` once
 * nobody has watched for [awayMs]: a socket that drops and comes back is not somebody leaving.
 *
 * Safe to call from any thread: sockets join and leave on the server's threads, the controller starts
 * and stops the camera on its own. [onIdle] and [onWatched] must only queue work.
 */
class CameraWatchers(
    private val scope: CoroutineScope,
    private val idleMs: Long = IDLE_MS,
    private val awayMs: Long = AWAY_MS,
    private val onWatched: (Boolean) -> Unit = {},
    private val onIdle: () -> Unit,
) {
    private val lock = Any()
    private var watchers = 0
    private var cameraOn = false
    private var countdown: Job? = null
    private var watched = false
    private var leaving: Job? = null

    /** Remotes watching right now. */
    val count: Int get() = synchronized(lock) { watchers }

    fun joined() = synchronized(lock) {
        watchers++
        cancelCountdown()
        leaving?.cancel()
        leaving = null
        if (!watched) {
            watched = true
            onWatched(true)
        }
    }

    fun left() = synchronized(lock) {
        if (watchers > 0) watchers--
        countDownIfIdle()
        if (watchers == 0 && watched && leaving == null) {
            leaving = scope.launch {
                delay(awayMs)
                synchronized(lock) {
                    if (leaving !== coroutineContext.job) return@launch // somebody came back just now
                    leaving = null
                    watched = false
                    onWatched(false)
                }
            }
        }
    }

    fun cameraStarted() = synchronized(lock) {
        cameraOn = true
        countDownIfIdle()
    }

    fun cameraStopped() = synchronized(lock) {
        cameraOn = false
        cancelCountdown()
    }

    private fun countDownIfIdle() {
        if (!cameraOn || watchers > 0 || countdown != null) return
        countdown = scope.launch {
            delay(idleMs)
            val current = synchronized(lock) {
                // A countdown cancelled while it was already finishing is no longer the current one.
                (countdown === coroutineContext.job).also { if (it) countdown = null }
            }
            if (current) onIdle()
        }
    }

    private fun cancelCountdown() {
        countdown?.cancel()
        countdown = null
    }

    companion object {
        /** Nobody watching for this long turns the camera off. */
        const val IDLE_MS = 30_000L

        /** Nobody watching for this long counts as away. */
        const val AWAY_MS = 5_000L
    }
}
