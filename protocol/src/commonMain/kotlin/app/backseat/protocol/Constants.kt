package app.backseat.protocol

/** Bumped with every new command or state field: 3 since pairing with a code and the encrypted link. */
const val PROTOCOL_VERSION = 3
const val DEFAULT_PORT = 8765
const val SERVICE_TYPE = "_backseat._tcp"
const val BRIGHTNESS_MAX = 10
const val SEEK_STEP_MS = 10_000L

/**
 * The largest camera frame (one JPEG, one WebSocket message). The Android's encoder aims under it, its
 * server drops anything larger, and the remote's camera socket refuses anything larger.
 */
const val CAMERA_MAX_FRAME_BYTES = 64 * 1024

/** The HTTP and WebSocket paths of version 3. */
object Paths {
    const val PING = "/v3/ping"
    const val PAIR = "/v3/pair"
    const val CONTROL = "/v3/control"
    const val CAMERA = "/v3/camera"
}
