package app.backseat.child.camera

import app.backseat.protocol.CAMERA_MAX_FRAME_BYTES

/** JPEG qualities a camera frame is tried at, in order: the normal one, then lower ones for a frame that is too big. */
val FRAME_QUALITIES = listOf(60, 40, 25)

/** A compressed frame and the quality it was made at. */
class FittedFrame(val bytes: ByteArray, val quality: Int)

/**
 * Compresses at each of [qualities] in turn ([compress] gives the JPEG at a quality) and returns the
 * first result of at most [limit] bytes, so a normal frame costs one compression. When none fits, the
 * last result: the server drops it, and says so.
 */
fun fitFrame(
    limit: Int = CAMERA_MAX_FRAME_BYTES,
    qualities: List<Int> = FRAME_QUALITIES,
    compress: (quality: Int) -> ByteArray,
): FittedFrame {
    var fitted: FittedFrame? = null
    for (quality in qualities) {
        val frame = FittedFrame(compress(quality), quality)
        if (frame.bytes.size <= limit) return frame
        fitted = frame
    }
    return checkNotNull(fitted) { "no quality to try" }
}
