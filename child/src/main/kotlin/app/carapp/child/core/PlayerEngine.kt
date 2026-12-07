package app.carapp.child.core

import kotlinx.coroutines.flow.Flow

sealed interface EngineEvent {
    /** The loaded video played to its end. */
    data object Ended : EngineEvent

    /** The loaded video cannot be played. */
    data object Error : EngineEvent

    /** The engine started or stopped actually playing. */
    data class PlayingChanged(val playing: Boolean) : EngineEvent
}

/** The video player. Called only from the controller's single coroutine. */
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
