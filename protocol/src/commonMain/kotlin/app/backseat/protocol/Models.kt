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
    /** The screen's brightness; while sleeping, the level of the light on the otherwise black screen (0 at first). */
    val brightness: Int = BRIGHTNESS_MAX,
    val locked: Boolean = false,
    val sleeping: Boolean = false,
    val cameraOn: Boolean = false,
    /** The camera's night setting, whether or not the camera is on. */
    val night: Boolean = false,
    /** Whether the camera in use has a night setting at all. */
    val nightAvailable: Boolean = false,
    /** Whether the player may use its microphone, so a remote can listen on `/v3/audio`. */
    val soundAvailable: Boolean = false,
    val libraryRevision: Int = 0,
    /**
     * The player phone's battery, 0 to 100; null when unknown. Both this and [charging] have
     * defaults, so a state without them still decodes and an older remote ignores them.
     */
    val batteryPercent: Int? = null,
    /** Power is connected to the player phone (plugged in), whatever the charger is doing. */
    val charging: Boolean = false,
    /** Whether the player hands out its videos on `/v3/files`; false from a player that does not know how. */
    val filesAvailable: Boolean = false,
    /** Whether it also takes videos in there. */
    val takesFiles: Boolean = false,
    /** Whether the player can fetch shows from a NAS (`/v3/nas`). */
    val fetchesFromNas: Boolean = false,
    /** Whether the player knows [Command.SetEpisodeLimit]. */
    val limitsEpisodes: Boolean = false,
    /** How many episodes may still play, the current one included; null without a limit. */
    val episodesLeft: Int? = null,
    /** The last episode is over: the player shows its note, locked, until a parent goes on. */
    val episodesOver: Boolean = false,
)
