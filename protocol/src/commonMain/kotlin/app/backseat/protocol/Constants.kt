package app.backseat.protocol

/** Bumped with every new command or state field: 2 since SetSleep, SetCamera and the camera socket. */
const val PROTOCOL_VERSION = 2
const val DEFAULT_PORT = 8765
const val SERVICE_TYPE = "_backseat._tcp"
const val BRIGHTNESS_MAX = 10
const val SEEK_STEP_MS = 10_000L

/**
 * The largest camera frame (one JPEG, one WebSocket message). The Android's encoder aims under it, its
 * server drops anything larger, and the remote's camera socket refuses anything larger.
 */
const val CAMERA_MAX_FRAME_BYTES = 64 * 1024
