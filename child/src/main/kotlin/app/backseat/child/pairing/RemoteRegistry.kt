package app.backseat.child.pairing

import app.backseat.child.core.StateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The remotes this player serves, shared by both links and the settings screen. Safe from any thread.
 * A link learns that its remote was removed by watching [remotes].
 */
class RemoteRegistry(private val store: StateStore, private val wallClock: () -> Long = System::currentTimeMillis) {

    val playerId: String = store.playerId

    private val lock = Any()
    private val _remotes = MutableStateFlow(store.remotes)

    /** The paired remotes, in the order added. Their `key` arrays are the registry's own: never change them ([keyOf] gives a copy). */
    val remotes: StateFlow<List<PairedRemote>> = _remotes.asStateFlow()

    /** The pairing key of [remoteId], or null when no such remote is paired. */
    fun keyOf(remoteId: String): ByteArray? = _remotes.value.firstOrNull { it.id == remoteId }?.key?.copyOf()

    /** Keeps a remote that just paired; one with the same id is replaced. */
    fun add(id: String, name: String, key: ByteArray): PairedRemote {
        val remote = PairedRemote(id, name, wallClock(), key.copyOf())
        change { list -> list.filterNot { it.id == id } + remote }
        return remote
    }

    fun remove(id: String) = change { list -> list.filterNot { it.id == id } }

    fun removeAll() = change { emptyList() }

    // One change at a time, so the store and the flow end with the same list. The store never calls
    // back into the registry, and setting a StateFlow does not wait for its collectors.
    private fun change(edit: (List<PairedRemote>) -> List<PairedRemote>) = synchronized(lock) {
        val list = edit(_remotes.value)
        store.remotes = list
        _remotes.value = list
    }
}
