package app.backseat.remote.nas

import app.backseat.protocol.NasPlace
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasReply
import app.backseat.protocol.NasRequest
import app.backseat.protocol.NasStatus
import app.backseat.remote.net.NasLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** What the screen shows. */
data class NasUi(
    /** Null until the player has answered. */
    val status: NasStatus? = null,
    /** The player does not answer; it is asked again. */
    val lost: Boolean = false,
    /** Found on the player's network; null while it still looks. */
    val places: List<NasPlace>? = null,
    /** The folder being looked into, to choose where the shows are; null when that is not going on. */
    val at: String? = null,
    /** The folders in [at]; null while they are fetched. */
    val folders: List<String>? = null,
    val signingIn: Boolean = false,
    /** What came of the last thing asked for; the state's own problem is in [status]. */
    val problem: NasProblem? = null,
)

/**
 * Behind the screen "From the NAS": asks the player, which does the work, while [run] runs. It keeps nothing;
 * above all not the password, which is gone from here once it was sent.
 */
class NasPanel(private val open: suspend () -> NasLink) {
    private val _ui = MutableStateFlow(NasUi())
    val ui: StateFlow<NasUi> = _ui.asStateFlow()

    private val todo = Channel<NasRequest>(Channel.UNLIMITED)

    fun signIn(address: String, share: String, user: String, password: String) {
        _ui.update { it.copy(signingIn = true, problem = null) }
        todo.trySend(NasRequest.SignIn(address, share, user, password))
    }

    /** Looks into the folder [path], to choose it or one inside. */
    fun look(path: String) {
        _ui.update { it.copy(at = path, folders = null, problem = null) }
        todo.trySend(NasRequest.Folders(path))
    }

    /** The folder being looked into is the one. */
    fun choose() {
        val at = _ui.value.at ?: return
        todo.trySend(NasRequest.Use(at))
        _ui.update { it.copy(at = null, folders = null, status = it.status?.copy(root = at, shows = emptyList(), looking = true)) }
    }

    /** Leaves the choice of a folder as it was. */
    fun stopChoosing() = _ui.update { it.copy(at = null, folders = null, problem = null) }

    fun want(show: String, wanted: Boolean) {
        // Shown at once; the player's own word follows.
        _ui.update { ui -> ui.copy(status = ui.status?.copy(shows = ui.status.shows.map { if (it.name == show) it.copy(wanted = wanted) else it })) }
        todo.trySend(NasRequest.Want(show, wanted))
    }

    fun forget() {
        _ui.update { NasUi(status = NasStatus()) }
        todo.trySend(NasRequest.Forget)
        todo.trySend(NasRequest.Find)
    }

    /** Until cancelled: while the screen is open. */
    suspend fun run() {
        _ui.value = NasUi()
        while (todo.tryReceive().isSuccess) continue
        while (true) {
            var link: NasLink? = null
            try {
                link = open()
                serve(link)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // What was asked for is dropped: a tick that did not arrive shows as it is once the player answers again.
                while (todo.tryReceive().isSuccess) continue
                _ui.update { it.copy(lost = true, signingIn = false) }
            } finally {
                link?.close()
            }
            delay(RETRY_MS)
        }
    }

    private suspend fun serve(link: NasLink) {
        handle(NasRequest.Status, link.ask(NasRequest.Status))
        val status = _ui.value.status
        if (status?.address == null) handle(NasRequest.Find, link.ask(NasRequest.Find))
        while (true) {
            val request = withTimeoutOrNull(POLL_MS) { todo.receive() } ?: NasRequest.Status
            handle(request, link.ask(request))
        }
    }

    private fun handle(request: NasRequest, reply: NasReply) {
        _ui.update { ui ->
            when (reply) {
                is NasReply.Now -> when {
                    // Something asked for meanwhile would flicker back to what it was.
                    (request == NasRequest.Status || request is NasRequest.Want) && !todo.isEmpty -> ui.copy(lost = false)
                    else -> ui.copy(status = reply.status, lost = false, signingIn = ui.signingIn && request !is NasRequest.SignIn)
                }
                is NasReply.Places -> ui.copy(places = reply.places)
                // An answer to a folder left meanwhile is of no use.
                is NasReply.Inside -> if ((request as? NasRequest.Folders)?.path == ui.at) ui.copy(folders = reply.folders) else ui
                is NasReply.Failed -> ui.copy(problem = reply.problem, signingIn = false, folders = if (request is NasRequest.Folders) emptyList() else ui.folders)
            }
        }
        val now = _ui.value
        if (now.status?.address != null && now.status.root == null && now.at == null) look("")
    }

    private companion object {
        const val POLL_MS = 1_500L
        const val RETRY_MS = 2_000L
    }
}
