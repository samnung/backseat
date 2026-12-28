package app.backseat.child.nas

import kotlinx.serialization.Serializable

/** All the player keeps about the NAS. */
@Serializable
data class NasMemory(
    val account: NasAccount,
    val serverId: String,
    val root: String? = null,
    /** The shows wanted, each with the videos of it that need not be fetched any more ([Episode.key]). */
    val wanted: Map<String, Set<String>> = emptyMap(),
)

/** Survives a restart, encrypted; null when there is no NAS, or what was kept cannot be read. */
interface NasStore {
    var memory: NasMemory?
}
