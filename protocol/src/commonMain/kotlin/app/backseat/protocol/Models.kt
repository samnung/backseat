package app.backseat.protocol

import kotlinx.serialization.Serializable

@Serializable
data class VideoItem(
    val id: String,
    val title: String,
    val section: String,
    val durationMs: Long,
    val positionMs: Long,
    val playable: Boolean,
)

@Serializable
data class LibrarySection(val name: String, val videos: List<VideoItem>)

@Serializable
data class LibraryResponse(
    val revision: Int,
    val continueVideoId: String?,
    val sections: List<LibrarySection>,
)

@Serializable
data class PlayerState(
    val protocolVersion: Int = PROTOCOL_VERSION,
    val videoId: String? = null,
    val title: String? = null,
    val playing: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volume: Int = 0,
    val volumeMax: Int = 0,
    val brightness: Int = BRIGHTNESS_MAX,
    val locked: Boolean = false,
    val sleeping: Boolean = false,
    val cameraOn: Boolean = false,
    val libraryRevision: Int = 0,
    /**
     * The player phone's battery, 0 to 100; null when unknown. With [charging], added after version 2 with
     * defaults, so a state without them still decodes and an older remote ignores them.
     */
    val batteryPercent: Int? = null,
    /** Power is connected to the player phone (plugged in), whatever the charger is doing. */
    val charging: Boolean = false,
)
