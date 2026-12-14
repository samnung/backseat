package app.backseat.remote.net

import app.backseat.protocol.Codec
import app.backseat.protocol.Command
import app.backseat.protocol.LibraryResponse
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.PlayerHandshake
import app.backseat.protocol.secure.PlayerPairing
import app.backseat.protocol.secure.SecureSession
import app.backseat.protocol.thumbReply
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel as Queue

/**
 * One in-memory connection. The remote uses it as a [MessagePipe]; the player end reads [fromRemote]
 * and answers with [toRemote]. Closing either end ends the connection for both.
 */
class MemoryPipe : MessagePipe {
    private val remoteBound = Queue<ByteArray>(Queue.UNLIMITED)
    private val playerBound = Queue<ByteArray>(Queue.UNLIMITED)

    var closed = false
        private set

    /** Runs before each message the remote sends: false refuses it; it may also suspend or throw. */
    var beforeSend: suspend (ByteArray) -> Boolean = { true }

    override val incoming: ReceiveChannel<ByteArray> get() = remoteBound

    override suspend fun send(message: ByteArray): Boolean = beforeSend(message) && playerBound.trySend(message).isSuccess

    override fun close() {
        closed = true
        remoteBound.close()
        playerBound.close()
    }

    val fromRemote: ReceiveChannel<ByteArray> get() = playerBound

    fun toRemote(message: ByteArray): Boolean = remoteBound.trySend(message).isSuccess
}

/**
 * The player's end of in-memory connections, built from the real [PlayerPairing] and [PlayerHandshake],
 * and answering a control session as the real player does: a state at once, one library or `too_large`
 * per request, one thumbnail reply per request.
 */
class FakePlayer(private val scope: CoroutineScope, var code: String = "123456") {
    val playerId: String = PairingWire.newId()

    /** The remotes this player knows: id to key. Pairing adds to it. */
    val remotes = mutableMapOf<String, ByteArray>()

    /** What the player kept of each exchange that finished, and the reason of each that failed. */
    val paired = mutableListOf<PlayerPairing.Step.Paired>()
    val failures = mutableListOf<PairingFailure>()

    /** Set to refuse every exchange with this reason, right after the remote's key. */
    var refusal: PairingFailure? = null

    enum class AfterKey { GoOn, FallSilent, HangUp }

    /** What the player does once it has sent its key in an exchange. */
    var afterKey = AfterKey.GoOn

    var state = PlayerState(volume = 5)

    /** The library to answer with; null answers `too_large`. */
    var library: LibraryResponse? = null

    /** Set to leave library requests unanswered. */
    var holdLibrary = false

    /** Pictures by video id; a video not listed has none. */
    var thumbs: Map<String, ByteArray> = emptyMap()

    /** Set to keep thumbnail requests in [heldThumbs] until [answerThumb]. */
    var holdThumbs = false
    val heldThumbs = mutableListOf<String>()

    val requests = mutableListOf<Request>()
    val commands: List<Command> get() = requests.filterIsInstance<Request.Cmd>().map { it.command }

    /** Every message the player got on its connections, raw. */
    val received = mutableListOf<ByteArray>()

    private var control: Control? = null

    private class Control(val pipe: MemoryPipe, val session: SecureSession)

    /** A new connection on which the player runs one pairing exchange. */
    fun pairingPipe(): MemoryPipe = MemoryPipe().also { pipe -> scope.launch { servePairing(pipe) } }

    /** A new connection on which the player runs a handshake and then a control session. */
    fun controlPipe(): MemoryPipe = MemoryPipe().also { pipe -> scope.launch { serveControl(pipe) } }

    /** Sends [state] on the control session. */
    fun push(state: PlayerState) {
        this.state = state
        reply(Reply.State(state))
    }

    /** Answers a held thumbnail request. */
    fun answerThumb(videoId: String) {
        reply(thumbReply(videoId, thumbs[videoId]))
    }

    /** Sends a message the remote cannot open: bytes no key of this session sealed. */
    fun sendUnopenable() {
        val control = checkNotNull(control)
        control.pipe.toRemote(ByteArray(40) { it.toByte() })
    }

    private fun reply(reply: Reply) {
        val control = checkNotNull(control) { "no control session" }
        control.pipe.toRemote(control.session.seal(Codec.encode(reply)))
    }

    private suspend fun next(pipe: MemoryPipe): ByteArray? =
        pipe.fromRemote.receiveCatching().getOrNull()?.also { received += it }

    private suspend fun servePairing(pipe: MemoryPipe) {
        var message = next(pipe) ?: return
        refusal?.let {
            pipe.toRemote(PairingWire.failed(it))
            return
        }
        val exchange = PlayerPairing(code, playerId, PairingWire.newId())
        var keySent = false
        while (true) {
            when (val step = exchange.receive(message)) {
                is PlayerPairing.Step.Send -> step.messages.forEach { pipe.toRemote(it) }
                is PlayerPairing.Step.Paired -> {
                    remotes[step.remoteId] = step.key
                    paired += step
                    return
                }
                is PlayerPairing.Step.Failed -> {
                    step.messages.forEach { pipe.toRemote(it) }
                    failures += step.reason
                    return
                }
            }
            if (!keySent) {
                keySent = true
                when (afterKey) {
                    AfterKey.GoOn -> Unit
                    AfterKey.FallSilent -> awaitCancellation()
                    AfterKey.HangUp -> {
                        pipe.close()
                        return
                    }
                }
            }
            message = next(pipe) ?: return
        }
    }

    private suspend fun serveControl(pipe: MemoryPipe) {
        val handshake = PlayerHandshake(Channel.Control, keyOf = { remotes[it] })
        val hello = next(pipe) ?: return
        when (val answer = handshake.receiveHello(hello)) {
            is PlayerHandshake.Answer.Welcome -> pipe.toRemote(answer.message)
            is PlayerHandshake.Answer.NotPaired -> {
                pipe.toRemote(answer.message)
                pipe.close()
                return
            }
            PlayerHandshake.Answer.Bad -> {
                pipe.close()
                return
            }
        }
        val session = next(pipe)?.let { handshake.receiveReady(it) }
        if (session == null) {
            pipe.close()
            return
        }
        control = Control(pipe, session)
        reply(Reply.State(state))
        while (true) {
            val sealed = next(pipe) ?: return
            val plain = session.open(sealed)
            if (plain == null) {
                pipe.close()
                return
            }
            val request = Codec.decodeRequest(plain) ?: continue
            requests += request
            when (request) {
                is Request.Cmd -> Unit
                Request.GetLibrary -> if (!holdLibrary) reply(library?.let { Reply.Library(it) } ?: Reply.Error(Reply.Error.TOO_LARGE))
                is Request.GetThumb -> if (holdThumbs) heldThumbs += request.videoId else answerThumb(request.videoId)
            }
        }
    }
}
