package app.backseat.child.core

import kotlinx.coroutines.flow.Flow

sealed interface EngineEvent {
    /** The video loaded from [uri] played to its end. */
    data class Ended(val uri: String) : EngineEvent

    /** The video loaded from [uri] cannot be played. */
    data class Error(val uri: String) : EngineEvent

    /**
     * The video loaded from [uri] is really playing: frames are moving, not just asked for. A failure
     * after this is not the second in a row of an advance chain.
     */
    data class Started(val uri: String) : EngineEvent

    /** The engine started or stopped actually playing. */
    data class PlayingChanged(val playing: Boolean) : EngineEvent
}

/**
 * The video player. Called only from the controller's single coroutine.
 *
 * Every [EngineEvent.Ended] and [EngineEvent.Error] carries the uri that was passed to [load] for
 * the item it belongs to, so an event that arrives after another video was loaded can be told apart.
 */
interface PlayerEngine {
    val events: Flow<EngineEvent>

    /** Position in the loaded video; meaningless when nothing is loaded. */
    val positionMs: Long

    /** Duration of the loaded video, or 0 while the engine does not know it yet. */
    val durationMs: Long

    fun load(uri: String, startMs: Long)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun stop()
}
