package app.backseat.protocol.secure

private const val PLAYER_KEY = 0x02
private const val REMOTE_COMMIT = 0x03
private const val PLAYER_COMMIT_REVEAL = 0x04
private const val REMOTE_REVEAL = 0x05
private const val PLAYER_CLOSING = 0x06
private const val REMOTE_CLOSING = 0x07
private const val FAILED = 0x08

private const val CODE_DIGITS = 6
private const val ID_BYTES = 8
private const val POINT_BYTES = 65
private const val COMMITMENT_BYTES = 32
private const val MAX_NAME_BYTES = 64
private const val KEYS_BYTES = 160

// Sizes of the messages that have a fixed one, type byte included.
private const val KEY_MESSAGE = 1 + POINT_BYTES
private const val COMMIT_MESSAGE = 2 + COMMITMENT_BYTES
private const val COMMIT_REVEAL_MESSAGE = 2 + COMMITMENT_BYTES + NONCE_BYTES
private const val REVEAL_MESSAGE = 2 + NONCE_BYTES

/** Why an exchange ended without a pairing; [reason] is the byte a Failed message carries. */
enum class PairingFailure(val reason: Int) {
    NoMatch(1),
    Closed(2),
    Busy(3),
    BadMessage(4),
}

/** The pieces of the pairing exchange that the code around it needs: ids, codes, and its messages. */
object PairingWire {
    /** The type of the first message of an exchange, which the player sees before any other. */
    const val REMOTE_KEY = 0x01

    fun failed(reason: PairingFailure): ByteArray = byteArrayOf(FAILED.toByte(), reason.reason.toByte())

    fun isPairing(message: ByteArray): Boolean =
        message.isNotEmpty() && message[0].toInt() in REMOTE_KEY..FAILED

    /** A fresh id: 8 random bytes as 16 lowercase hex characters. */
    fun newId(random: (Int) -> ByteArray = SystemCrypto::random): String {
        val bytes = random(ID_BYTES)
        check(bytes.size == ID_BYTES) { "the random source gave ${bytes.size} bytes, not $ID_BYTES" }
        return bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    /** True for six ASCII digits. Other scripts' digits are refused: they would not reach the keys the same way. */
    fun isCode(text: String): Boolean = text.length == CODE_DIGITS && text.all { it in '0'..'9' }

    /** True for an id as the protocol writes it: 16 characters, each 0-9 or a-f. */
    fun isId(text: String): Boolean = text.length == ID_CHARS && text.all { it in '0'..'9' || it in 'a'..'f' }
}

/**
 * The keys a finished exchange gives both sides: the pairing key, then the keys that seal the two
 * closing messages. [transcript] is every message of types 0x01 to 0x05, as sent; [code] goes into the
 * info, so two sides with different codes never get the same keys.
 */
internal fun derivePairingKeys(secret: ByteArray, transcript: ByteArray, code: String): ByteArray {
    require(PairingWire.isCode(code)) { "a code is six digits 0-9" }
    val info = "backseat pairing v1".encodeToByteArray() + code.encodeToByteArray()
    return hkdfSha256(secret, SystemCrypto.sha256(transcript), info, KEYS_BYTES)
}

private class PairingKeys(okm: ByteArray) {
    val pairingKey: ByteArray = okm.copyOfRange(0, 32)
    val playerToRemote = SealKeys(okm.copyOfRange(32, 64), okm.copyOfRange(64, 96))
    val remoteToPlayer = SealKeys(okm.copyOfRange(96, 128), okm.copyOfRange(128, 160))
}

// The labels keep a commitment of one side from passing for one of the other.
private const val REMOTE_LABEL = 'r'
private const val PLAYER_LABEL = 'p'

private fun commitment(nonce: ByteArray, label: Char, ownKey: ByteArray, otherKey: ByteArray, round: Int, digit: Byte): ByteArray =
    SystemCrypto.hmacSha256(nonce, byteArrayOf(label.code.toByte()) + ownKey + otherKey + byteArrayOf(round.toByte(), digit))

/** The code's digits as their values 0..9, as the commitments take them. */
private fun digitsOf(code: String): ByteArray = ByteArray(CODE_DIGITS) { (code[it] - '0').toByte() }

private fun ByteArray.isMessage(type: Int, size: Int): Boolean = this.size == size && this[0].toInt() == type

private fun ByteArray.isType(type: Int): Boolean = isNotEmpty() && this[0].toInt() == type

/** The reason in the other side's Failed message, or null when [message] is not one. */
private fun toldFailure(message: ByteArray): PairingFailure? {
    if (!message.isMessage(FAILED, 2)) return null
    return PairingFailure.entries.firstOrNull { it.reason == message[1].toInt() } ?: PairingFailure.BadMessage
}

/**
 * The remote's side of one pairing exchange: [start], then [receive] each message of the player.
 *
 * In each round the remote commits first and reveals last: its nonce goes out only after the player's
 * commitment for the round has been checked against the remote's own digit. So a device posing as the
 * player learns no digit it did not already know. Not thread-safe: one exchange, one caller.
 */
class RemotePairing(
    private val code: String,
    name: String,
    private val random: (Int) -> ByteArray = SystemCrypto::random,
    private val keyPair: P256KeyPair = SystemCrypto.p256Generate(),
) {
    sealed interface Step {
        /** Send [messages], in order, and wait for the player. */
        class Send(val messages: List<ByteArray>) : Step

        /** Send [messages]; the exchange is over and [pairing] is ready to keep. */
        class Paired(val messages: List<ByteArray>, val pairing: Pairing) : Step

        /** The exchange is over. [messages] is the Failed message to send, or empty when the player said so. */
        class Failed(val messages: List<ByteArray>, val reason: PairingFailure) : Step
    }

    private enum class Phase { NotStarted, AwaitingPlayerKey, AwaitingCommitReveal, AwaitingClosing, Finished }

    private val name = name.encodeToByteArray()
    private val digits: ByteArray

    private var phase = Phase.NotStarted
    private var round = 0
    private var transcript = ByteArray(0)
    private var playerKey = ByteArray(0)
    private var secret = ByteArray(0)
    private var ownNonce = ByteArray(0)
    private var keys: PairingKeys? = null

    init {
        require(PairingWire.isCode(code)) { "a code is six digits 0-9" }
        require(this.name.size in 1..MAX_NAME_BYTES) { "a name is 1 to $MAX_NAME_BYTES bytes of UTF-8, was ${this.name.size}" }
        digits = digitsOf(code)
    }

    /** The first message, RemoteKey. Called once, before [receive]. */
    fun start(): ByteArray {
        check(phase == Phase.NotStarted) { "an exchange starts once" }
        val message = byteArrayOf(PairingWire.REMOTE_KEY.toByte()) + keyPair.publicKey
        transcript += message
        phase = Phase.AwaitingPlayerKey
        return message
    }

    /** The next step after [message]. After [Step.Paired] or [Step.Failed] it is always a failure with nothing to send. */
    fun receive(message: ByteArray): Step {
        check(phase != Phase.NotStarted) { "start comes before receive" }
        val waiting = phase
        // Over unless a step moves it on, so a step that throws leaves nothing half done to go on from.
        phase = Phase.Finished
        if (waiting == Phase.Finished) return Step.Failed(emptyList(), PairingFailure.BadMessage)
        val told = toldFailure(message)
        return when {
            told != null -> Step.Failed(emptyList(), told)
            waiting == Phase.AwaitingPlayerKey && message.isMessage(PLAYER_KEY, KEY_MESSAGE) -> onPlayerKey(message)
            waiting == Phase.AwaitingCommitReveal && message.isMessage(PLAYER_COMMIT_REVEAL, COMMIT_REVEAL_MESSAGE) &&
                message[1].toInt() == round -> onCommitReveal(message)
            waiting == Phase.AwaitingClosing && message.isType(PLAYER_CLOSING) -> onClosing(message)
            else -> fail(PairingFailure.BadMessage)
        }
    }

    private fun fail(reason: PairingFailure) = Step.Failed(listOf(PairingWire.failed(reason)), reason)

    private fun onPlayerKey(message: ByteArray): Step {
        val key = message.copyOfRange(1, message.size)
        secret = SystemCrypto.p256SharedSecret(keyPair, key) ?: return fail(PairingFailure.BadMessage)
        playerKey = key
        transcript += message
        val commit = commit()
        phase = Phase.AwaitingCommitReveal
        return Step.Send(listOf(commit))
    }

    // A fresh nonce for every round: one used twice would let the player open an old commitment anew.
    private fun commit(): ByteArray {
        ownNonce = nonce(random)
        val message = byteArrayOf(REMOTE_COMMIT.toByte(), round.toByte()) +
            commitment(ownNonce, REMOTE_LABEL, keyPair.publicKey, playerKey, round, digits[round])
        transcript += message
        return message
    }

    private fun onCommitReveal(message: ByteArray): Step {
        transcript += message
        val claimed = message.copyOfRange(2, 2 + COMMITMENT_BYTES)
        val playerNonce = message.copyOfRange(2 + COMMITMENT_BYTES, message.size)
        val expected = commitment(playerNonce, PLAYER_LABEL, playerKey, keyPair.publicKey, round, digits[round])
        // The player has to show it knew this digit before the remote's nonce goes out.
        if (!constantTimeEquals(claimed, expected)) return fail(PairingFailure.NoMatch)
        val reveal = byteArrayOf(REMOTE_REVEAL.toByte(), round.toByte()) + ownNonce
        transcript += reveal
        if (round < CODE_DIGITS - 1) {
            round++
            val commit = commit()
            phase = Phase.AwaitingCommitReveal
            return Step.Send(listOf(reveal, commit))
        }
        keys = PairingKeys(derivePairingKeys(secret, transcript, code))
        phase = Phase.AwaitingClosing
        return Step.Send(listOf(reveal))
    }

    private fun onClosing(message: ByteArray): Step {
        val keys = keys ?: return fail(PairingFailure.BadMessage)
        val plain = Opener(keys.playerToRemote).open(message.copyOfRange(1, message.size))
        if (plain == null || plain.size != 2 * ID_CHARS) return fail(PairingFailure.BadMessage)
        val playerId = plain.decodeToString(0, ID_CHARS)
        val remoteId = plain.decodeToString(ID_CHARS, 2 * ID_CHARS)
        if (!PairingWire.isId(playerId) || !PairingWire.isId(remoteId)) return fail(PairingFailure.BadMessage)
        val closing = byteArrayOf(REMOTE_CLOSING.toByte()) + Sealer(keys.remoteToPlayer).seal(name)
        return Step.Paired(listOf(closing), Pairing(playerId, remoteId, keys.pairingKey.copyOf()))
    }
}

/**
 * The player's side of one pairing exchange: [receive] each message of the remote, from RemoteKey on.
 * [playerId] is the player's own id; [remoteId] is the id it gives this remote.
 *
 * In each round the player answers the remote's commitment with its own and its nonce at once, then
 * checks the remote's nonce when it comes. It never reveals for a round before it holds the remote's
 * commitment for it, nor for the next round before this one checked out. Not thread-safe: one
 * exchange, one caller.
 */
class PlayerPairing(
    private val code: String,
    private val playerId: String,
    private val remoteId: String,
    private val random: (Int) -> ByteArray = SystemCrypto::random,
    private val keyPair: P256KeyPair = SystemCrypto.p256Generate(),
) {
    sealed interface Step {
        /** Send [messages], in order (there may be none), and wait for the remote. */
        class Send(val messages: List<ByteArray>) : Step

        /** The exchange is over: keep the remote [remoteId], called [name], with [key]. */
        class Paired(val remoteId: String, val name: String, val key: ByteArray) : Step

        /** The exchange is over. [messages] is the Failed message to send, or empty when the remote said so. */
        class Failed(val messages: List<ByteArray>, val reason: PairingFailure) : Step
    }

    private enum class Phase { AwaitingRemoteKey, AwaitingCommit, AwaitingReveal, AwaitingClosing, Finished }

    private val digits: ByteArray

    private var phase = Phase.AwaitingRemoteKey
    private var round = 0
    private var transcript = ByteArray(0)
    private var remoteKey = ByteArray(0)
    private var secret = ByteArray(0)
    private var remoteCommitment = ByteArray(0)
    private var keys: PairingKeys? = null

    /**
     * True from the moment the player has handed out its first nonce. From then on, anything but a
     * complete exchange may have cost a digit, so the caller counts it as a failed attempt.
     */
    var revealed: Boolean = false
        private set

    init {
        require(PairingWire.isCode(code)) { "a code is six digits 0-9" }
        require(PairingWire.isId(playerId)) { "the player id is $ID_CHARS lowercase hex characters" }
        require(PairingWire.isId(remoteId)) { "the remote id is $ID_CHARS lowercase hex characters" }
        digits = digitsOf(code)
    }

    /** The next step after [message]. After [Step.Paired] or [Step.Failed] it is always a failure with nothing to send. */
    fun receive(message: ByteArray): Step {
        val waiting = phase
        // Over unless a step moves it on, so a step that throws leaves nothing half done to go on from.
        phase = Phase.Finished
        if (waiting == Phase.Finished) return Step.Failed(emptyList(), PairingFailure.BadMessage)
        val told = toldFailure(message)
        return when {
            told != null -> Step.Failed(emptyList(), told)
            waiting == Phase.AwaitingRemoteKey && message.isMessage(PairingWire.REMOTE_KEY, KEY_MESSAGE) -> onRemoteKey(message)
            waiting == Phase.AwaitingCommit && message.isMessage(REMOTE_COMMIT, COMMIT_MESSAGE) &&
                message[1].toInt() == round -> onCommit(message)
            waiting == Phase.AwaitingReveal && message.isMessage(REMOTE_REVEAL, REVEAL_MESSAGE) &&
                message[1].toInt() == round -> onReveal(message)
            waiting == Phase.AwaitingClosing && message.isType(REMOTE_CLOSING) -> onClosing(message)
            else -> fail(PairingFailure.BadMessage)
        }
    }

    private fun fail(reason: PairingFailure) = Step.Failed(listOf(PairingWire.failed(reason)), reason)

    private fun onRemoteKey(message: ByteArray): Step {
        val key = message.copyOfRange(1, message.size)
        secret = SystemCrypto.p256SharedSecret(keyPair, key) ?: return fail(PairingFailure.BadMessage)
        remoteKey = key
        transcript += message
        val answer = byteArrayOf(PLAYER_KEY.toByte()) + keyPair.publicKey
        transcript += answer
        phase = Phase.AwaitingCommit
        return Step.Send(listOf(answer))
    }

    // The remote is bound to its digit now, so the player can show its own: commitment and nonce at once.
    private fun onCommit(message: ByteArray): Step {
        transcript += message
        remoteCommitment = message.copyOfRange(2, message.size)
        val ownNonce = nonce(random)
        val answer = byteArrayOf(PLAYER_COMMIT_REVEAL.toByte(), round.toByte()) +
            commitment(ownNonce, PLAYER_LABEL, keyPair.publicKey, remoteKey, round, digits[round]) + ownNonce
        transcript += answer
        revealed = true
        phase = Phase.AwaitingReveal
        return Step.Send(listOf(answer))
    }

    private fun onReveal(message: ByteArray): Step {
        transcript += message
        val remoteNonce = message.copyOfRange(2, message.size)
        val expected = commitment(remoteNonce, REMOTE_LABEL, remoteKey, keyPair.publicKey, round, digits[round])
        if (!constantTimeEquals(remoteCommitment, expected)) return fail(PairingFailure.NoMatch)
        if (round < CODE_DIGITS - 1) {
            round++
            phase = Phase.AwaitingCommit
            return Step.Send(emptyList())
        }
        val keys = PairingKeys(derivePairingKeys(secret, transcript, code)).also { keys = it }
        val ids = (playerId + remoteId).encodeToByteArray()
        phase = Phase.AwaitingClosing
        return Step.Send(listOf(byteArrayOf(PLAYER_CLOSING.toByte()) + Sealer(keys.playerToRemote).seal(ids)))
    }

    private fun onClosing(message: ByteArray): Step {
        val keys = keys ?: return fail(PairingFailure.BadMessage)
        val plain = Opener(keys.remoteToPlayer).open(message.copyOfRange(1, message.size))
        if (plain == null || plain.size !in 1..MAX_NAME_BYTES) return fail(PairingFailure.BadMessage)
        val name = try {
            plain.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            return fail(PairingFailure.BadMessage)
        }
        return Step.Paired(remoteId, name, keys.pairingKey.copyOf())
    }
}
