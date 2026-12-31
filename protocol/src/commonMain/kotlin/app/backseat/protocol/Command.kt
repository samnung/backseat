package app.backseat.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Remote -> child. The JSON "type" is the simple name of each case. */
@Serializable
sealed interface Command {
    @Serializable @SerialName("Play") data object Play : Command
    @Serializable @SerialName("Pause") data object Pause : Command
    @Serializable @SerialName("TogglePlay") data object TogglePlay : Command
    @Serializable @SerialName("Next") data object Next : Command
    @Serializable @SerialName("Previous") data object Previous : Command

    /** Saves the position of the loaded video and returns to the library; nothing loaded: ignored. */
    @Serializable @SerialName("Stop") data object Stop : Command

    @Serializable @SerialName("SeekTo") data class SeekTo(val positionMs: Long) : Command
    @Serializable @SerialName("SeekBy") data class SeekBy(val deltaMs: Long) : Command
    @Serializable @SerialName("PlayVideo") data class PlayVideo(val videoId: String) : Command

    @Serializable @SerialName("VolumeStep") data class VolumeStep(val delta: Int) : Command
    @Serializable @SerialName("BrightnessStep") data class BrightnessStep(val delta: Int) : Command

    @Serializable @SerialName("SetLock") data class SetLock(val locked: Boolean) : Command
    @Serializable @SerialName("SetSleep") data class SetSleep(val sleeping: Boolean) : Command
    @Serializable @SerialName("SetCamera") data class SetCamera(val on: Boolean) : Command

    /** The camera's night setting: longer exposure, fewer pictures. Remembered by the player. */
    @Serializable @SerialName("SetNight") data class SetNight(val on: Boolean) : Command

    /**
     * Stop after so many [episodes], the one that is playing included; null takes the limit away. Only to a
     * player that says [PlayerState.limitsEpisodes]. Ignored without a PIN, as a lock is.
     */
    @Serializable @SerialName("SetEpisodeLimit") data class SetEpisodeLimit(val episodes: Int?) : Command
}
