package app.backseat.child.library

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex

/**
 * Only one at a time brings a video in. A remote [lock]s; the NAS downloads [tryLock] and let go as soon as
 * somebody [awaited] it, because a parent with the app open comes first.
 */
class InboxTurn {
    private val mutex = Mutex()
    private val waiting = MutableStateFlow(0)
    val awaited: StateFlow<Int> = waiting.asStateFlow()

    suspend fun lock() {
        waiting.update { it + 1 }
        try {
            mutex.lock()
        } finally {
            waiting.update { it - 1 }
        }
    }

    fun tryLock(): Boolean = mutex.tryLock()
    fun unlock() = mutex.unlock()
}
