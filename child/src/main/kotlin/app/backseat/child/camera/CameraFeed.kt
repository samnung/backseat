package app.backseat.child.camera

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow

/**
 * The picture of the child for the remotes: JPEG frames while started, nothing else. No sound, and
 * nothing is written anywhere. [start] and [stop] are called only from the controller's coroutine.
 *
 * Failures are never errors for the child: the feed logs them once and reports them so the controller
 * can show the camera as off. Nothing appears on the child's screen either way.
 */
interface CameraFeed {
    /** JPEG frames, newest only: a collector that falls behind skips frames, it never queues them. */
    val frames: SharedFlow<ByteArray>

    /**
     * Starts the feed with the back camera when [useBackCamera], else the front one. Throws
     * [SecurityException] without the camera permission, after logging why. Anything else it throws is
     * unexpected: the caller reports it and calls [stop].
     */
    fun start(useBackCamera: Boolean)

    /** Stops the feed and releases the camera. Harmless when not started. */
    fun stop()

    /**
     * One item each time a started feed stops by itself because of a failure that came after [start]
     * returned (the camera is in use by another app, it could not be bound, it was disconnected). The
     * camera is already released then; the failure has been logged.
     */
    val failures: Flow<Unit>
}
