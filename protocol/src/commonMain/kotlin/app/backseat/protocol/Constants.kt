package app.backseat.protocol

/**
 * Both sides must have the same one, so it is bumped only for a change that an older build cannot work with:
 * 3 since pairing with a code and the encrypted link. A new state field gets a default instead (unknown keys
 * are ignored, and a missing one takes its default), and a new command gets a field that says the player
 * knows it, as [PlayerState.limitsEpisodes] does.
 */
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

/**
 * The sound of the car on `/v3/audio`: 16-bit little-endian samples, one channel, uncompressed (32 kB a
 * second, nothing on Wi-Fi), one piece of [CHUNK_MS] per message.
 */
object SoundFormat {
    const val SAMPLE_RATE = 16_000
    const val CHUNK_MS = 40
    const val CHUNK_BYTES = SAMPLE_RATE / 1_000 * CHUNK_MS * 2

    /** The remote refuses a message larger than this. */
    const val MAX_CHUNK_BYTES = 8 * 1024
}

/** The HTTP and WebSocket paths of version 3. */
object Paths {
    const val PING = "/v3/ping"
    const val PAIR = "/v3/pair"
    const val CONTROL = "/v3/control"
    const val CAMERA = "/v3/camera"
    const val AUDIO = "/v3/audio"
    const val FILES = "/v3/files"
    const val NAS = "/v3/nas"
}
