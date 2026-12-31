package app.backseat.remote.net

import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.RemoteHandshake
import app.backseat.protocol.secure.RemotePairing
import app.backseat.protocol.secure.SecureSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One connection to the player that carries whole messages: a WebSocket's binary frames, or Bluetooth's
 * reassembled messages. The pairing exchange, the handshake and [SecureLink] run on it, whatever it is.
 */
interface MessagePipe {
    /** One message per item, in order. Closes when the connection ends. */
    val incoming: ReceiveChannel<ByteArray>

    /**
     * False when [message] could not be sent, and from then on: once the connection has ended. A failure
     * is reported by returning false, never by throwing; only cancellation throws.
     */
    suspend fun send(message: ByteArray): Boolean

    /** Ends the connection; [incoming] then closes. */
    fun close()
}

sealed interface PairOutcome {
    /** Paired: keep [pairing]. */
    class Paired(val pairing: Pairing) : PairOutcome

    /** The two sides do not have the same code. */
    data object WrongCode : PairOutcome

    /** The player is not in pairing mode (any more). */
    data object Closed : PairOutcome

    /** Anything else: the player is busy with another remote, a message was wrong, the connection broke, or an answer took too long. */
    data object Failed : PairOutcome
}

/**
 * Runs one pairing exchange with [code], introducing this remote as [name]. Each answer of the player
 * must come within [stepTimeoutMs]. Leaves the pipe open, closing it is the caller's, but for one case:
 * a step the player does not answer at all in time closes it. The player answers every step at once,
 * even with Failed, so silence means its answers no longer arrive on this connection (over Bluetooth,
 * one the player has let go while the system kept it up); a new connection is the only way on.
 *
 * The pairing goes to [keep] the moment the exchange has made it: once the remote's closing message
 * has gone out, before [PairOutcome.Paired] is returned; and also when the caller is cancelled while that
 * message goes out, because the player may have it already. Whatever the caller still does after that
 * (wait for the player's close, resume) cannot lose it. One the player did not get is refused at the
 * next handshake, and the parent pairs again, as after any other lost pairing; a remote kept on the
 * player alone would stay there as a row that never connects.
 *
 * Throws [IllegalArgumentException] when [code] is not six digits or [name] not 1 to 64 bytes of UTF-8.
 */
suspend fun MessagePipe.pair(
    code: String,
    name: String,
    stepTimeoutMs: Long = 5_000,
    keep: (Pairing) -> Unit = {},
): PairOutcome {
    val exchange = RemotePairing(code, name)
    if (!send(exchange.start())) return PairOutcome.Failed
    while (true) {
        val received = withTimeoutOrNull(stepTimeoutMs) { incoming.receiveCatching() }
        if (received == null) {
            close()
            return PairOutcome.Failed
        }
        val message = received.getOrNull() ?: return PairOutcome.Failed // the connection ended
        when (val step = exchange.receive(message)) {
            is RemotePairing.Step.Send -> if (!sendAll(step.messages)) return PairOutcome.Failed
            is RemotePairing.Step.Paired -> {
                val sent = try {
                    sendAll(step.messages)
                } catch (e: CancellationException) {
                    keep(step.pairing)
                    throw e
                }
                // A closing message that cannot go out leaves the player without this remote: no use keeping it.
                if (!sent) return PairOutcome.Failed
                keep(step.pairing)
                return PairOutcome.Paired(step.pairing)
            }
            is RemotePairing.Step.Failed -> {
                sendAll(step.messages) // the player hears why, so it need not wait for its own timeout
                return when (step.reason) {
                    PairingFailure.NoMatch -> PairOutcome.WrongCode
                    PairingFailure.Closed -> PairOutcome.Closed
                    PairingFailure.Busy, PairingFailure.BadMessage -> PairOutcome.Failed
                }
            }
        }
    }
}

private suspend fun MessagePipe.sendAll(messages: List<ByteArray>): Boolean = messages.all { send(it) }

/** The player does not know this remote: its pairing is gone on the player's side. */
class NotPairedException : Exception("the player does not know this remote")

/**
 * Opens a session on [channel] with [pairing]: Hello, the player's answer, Ready, all within
 * [timeoutMs]. The session seals everything after it. Leaves the pipe open whatever happens.
 *
 * Throws [NotPairedException] when the player does not know this remote, [IllegalStateException] when
 * the connection ended, the answer was not one, or it did not come in time.
 */
suspend fun MessagePipe.handshake(pairing: Pairing, channel: Channel, timeoutMs: Long = 5_000): SecureSession {
    val handshake = RemoteHandshake(pairing, channel)
    val result = withTimeoutOrNull(timeoutMs) {
        if (!send(handshake.hello())) error("the connection ended before the handshake")
        val answer = incoming.receiveCatching().getOrNull() ?: error("the connection ended during the handshake")
        when (val result = handshake.receive(answer)) {
            is RemoteHandshake.Result.Established -> {
                if (!send(result.ready)) error("the connection ended during the handshake")
                result.session
            }
            RemoteHandshake.Result.NotPaired -> throw NotPairedException()
            RemoteHandshake.Result.Bad -> error("the player's answer is not a handshake")
        }
    }
    return result ?: error("no answer to the handshake within $timeoutMs ms")
}
