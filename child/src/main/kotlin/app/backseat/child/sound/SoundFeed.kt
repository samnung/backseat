package app.backseat.child.sound

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** What the phone hears. No android.* here, so the server runs in plain JVM tests. */
interface SoundFeed {
    /**
     * Pieces of sound as they are heard, in `SoundFormat`. The microphone runs only while somebody
     * collects this. A collector that is slow misses the oldest pieces and never delays another; one
     * that starts later never hears what was said before.
     */
    val chunks: Flow<ByteArray>
}

/** No microphone at all. */
object NoSound : SoundFeed {
    override val chunks: Flow<ByteArray> = emptyFlow()
}
