package app.backseat.child.nas

import app.backseat.protocol.NasPlace
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasReply
import app.backseat.protocol.NasRequest
import app.backseat.protocol.NasStatus
import kotlinx.coroutines.flow.StateFlow

/** Answers the remotes on `/v3/nas`. The password goes in here and never out again. */
class NasDesk(private val fetcher: NasFetcher, private val find: suspend () -> List<NasPlace>) {

    val status: StateFlow<NasStatus> get() = fetcher.status

    /** A parent opened the screen. */
    fun opened() = fetcher.opened()

    suspend fun answer(request: NasRequest): NasReply = try {
        when (request) {
            NasRequest.Status -> now()
            NasRequest.Find -> NasReply.Places(find())
            is NasRequest.SignIn -> {
                val address = request.address.trim().removePrefix("smb://").trim('/')
                fetcher.signIn(NasAccount(address, request.share.trim().trim('/', '\\'), request.user.trim(), request.password))
                now()
            }
            is NasRequest.Folders -> fetcher.folders(request.path)?.let { NasReply.Inside(it) } ?: NasReply.Failed(NasProblem.Refused)
            is NasRequest.Use -> now { fetcher.use(request.path) }
            is NasRequest.Want -> now { fetcher.want(request.show, request.wanted) }
            NasRequest.Forget -> now { fetcher.forget() }
        }
    } catch (e: NasException) {
        NasReply.Failed(e.problem)
    }

    private inline fun now(first: () -> Unit = {}): NasReply {
        first()
        return NasReply.Now(fetcher.status.value)
    }
}
