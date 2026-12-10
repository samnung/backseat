package app.backseat.child.engine

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.backseat.child.core.EngineEvent
import app.backseat.child.core.PlayerEngine
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * [PlayerEngine] on ExoPlayer. Build it, call it and release it on the main thread only: the player
 * belongs to the thread it is built on, and its listener is called there too.
 */
class ExoPlayerEngine(context: Context) : PlayerEngine {

    /** For the video surface only; playback is driven through the [PlayerEngine] calls. */
    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            /* handleAudioFocus = */ true,
        )
        .build()

    // Unlimited, so no event is ever dropped, whatever the collector is doing.
    private val channel = Channel<EngineEvent>(Channel.UNLIMITED)
    override val events: Flow<EngineEvent> = channel.receiveAsFlow()

    /** The uri passed to [load] for the item the player holds; null after [stop]. */
    private var currentUri: String? = null

    /** The last [EngineEvent.PlayingChanged] value sent. */
    private var reportedPlaying = false

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = reportPlaying()

        override fun onPlaybackStateChanged(playbackState: Int) {
            reportPlaying()
            if (playbackState == Player.STATE_ENDED) currentUri?.let { channel.trySend(EngineEvent.Ended(it)) }
        }

        // Ready and playing: frames are really moving (not just asked for, as PlayingChanged reports).
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) currentUri?.let { channel.trySend(EngineEvent.Started(it)) }
        }

        override fun onPlayerError(error: PlaybackException) {
            reportPlaying()
            currentUri?.let { channel.trySend(EngineEvent.Error(it)) }
        }
    }

    init {
        player.addListener(listener)
    }

    override val positionMs: Long get() = player.currentPosition

    override val durationMs: Long
        get() = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0

    override fun load(uri: String, startMs: Long) {
        // Set first: callbacks from the calls below already belong to the new item. ExoPlayer drops
        // updates the playback thread made for the old item once the new one is set, so a late
        // Ended or Error is never reported against the new uri.
        currentUri = uri
        player.setMediaItem(MediaItem.fromUri(uri), startMs)
        player.prepare()
        reportPlaying()
    }

    override fun play() = player.play()

    override fun pause() = player.pause()

    override fun seekTo(ms: Long) = player.seekTo(ms)

    override fun stop() {
        currentUri = null
        player.stop()
        reportPlaying()
    }

    /** Releases the player. Nothing may be called afterwards. */
    fun release() {
        player.removeListener(listener)
        player.release()
        channel.close()
    }

    /**
     * Playing means "meant to play": [Player.getPlayWhenReady] with an item loaded that has not ended
     * or failed. Buffering is not reported as a pause.
     */
    private fun reportPlaying() {
        val state = player.playbackState
        val playing = player.playWhenReady && currentUri != null &&
            state != Player.STATE_IDLE && state != Player.STATE_ENDED
        if (playing == reportedPlaying) return
        reportedPlaying = playing
        channel.trySend(EngineEvent.PlayingChanged(playing))
    }
}
