package app.backseat.child.ui

/**
 * Where to take a thumbnail frame from a video of [durationMs]: a tenth of the way in, at most 10 s
 * (the very first frame is often black); 1 s when the duration is not known.
 */
fun thumbnailFrameAtMs(durationMs: Long): Long =
    if (durationMs > 0) (durationMs / 10).coerceAtMost(MAX_FRAME_AT_MS) else UNKNOWN_DURATION_FRAME_AT_MS

private const val MAX_FRAME_AT_MS = 10_000L
private const val UNKNOWN_DURATION_FRAME_AT_MS = 1_000L
