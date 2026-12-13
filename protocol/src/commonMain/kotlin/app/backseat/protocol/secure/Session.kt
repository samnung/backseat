package app.backseat.protocol.secure

private const val ID_CHARS = 16
private const val NONCE_BYTES = 32

/** What a remote keeps of a pairing: both ids and the 32-byte key the pairing produced. */
class Pairing(val playerId: String, val remoteId: String, val key: ByteArray) {
    init {
        require(key.size == 32) { "a pairing key is 32 bytes, was ${key.size}" }
    }
}

/** The connection a session runs on. Each has its own keys, so a message cannot cross over. */
enum class Channel(val label: String) {
    Control("control"),
    Camera("camera"),
    Ble("ble"),
}

/** The type bytes of the messages that start a connection. Everything after them is sealed. */
object HandshakeWire {
    const val HELLO = 0x10
    const val WELCOME = 0x11
    const val NOT_PAIRED = 0x12

    fun isHandshake(message: ByteArray): Boolean =
        message.isNotEmpty() && message[0].toInt() in HELLO..NOT_PAIRED
}

/**
 * One end of a running link: seals what it sends and opens what it receives. Not thread-safe: a
 * caller with several senders seals and sends under one lock.
 */
class SecureSession internal constructor(private val sealer: Sealer, private val opener: Opener) {
    fun seal(plain: ByteArray): ByteArray = sealer.seal(plain)

    /** The plain text, or null when [sealed] does not verify. */
    fun open(sealed: ByteArray): ByteArray? = opener.open(sealed)
}

private fun sealKeys(pairingKey: ByteArray, rr: ByteArray, rp: ByteArray, channel: Channel, direction: String): SealKeys {
    val info = "backseat session v1 ${channel.label} $direction".encodeToByteArray()
    val okm = hkdfSha256(pairingKey, rr + rp, info, 64)
    return SealKeys(okm.copyOfRange(0, 32), okm.copyOfRange(32, 64))
}

private fun isLowerHex(bytes: ByteArray): Boolean =
    bytes.all { val c = it.toInt(); c in '0'.code..'9'.code || c in 'a'.code..'f'.code }

/** The remote's side of the handshake: [hello], then [receive] the player's answer. */
class RemoteHandshake(
    private val pairing: Pairing,
    private val channel: Channel,
    private val random: (Int) -> ByteArray = SystemCrypto::random,
) {
    sealed interface Result {
        /** Send [ready] to the player; [session] carries everything after it. */
        class Established(val ready: ByteArray, val session: SecureSession) : Result

        /** The player does not know this remote: the pairing is gone on its side. */
        data object NotPaired : Result

        data object Bad : Result
    }

    private var rr: ByteArray? = null

    /** The first message of the connection. Asking again gives the same one, with the same nonce. */
    fun hello(): ByteArray {
        val nonce = rr ?: random(NONCE_BYTES).also { rr = it }
        return byteArrayOf(HandshakeWire.HELLO.toByte()) + pairing.remoteId.encodeToByteArray() + nonce
    }

    fun receive(message: ByteArray): Result {
        val nonce = rr ?: return Result.Bad
        if (message.size == 1 && message[0].toInt() == HandshakeWire.NOT_PAIRED) return Result.NotPaired
        if (message.size != 1 + NONCE_BYTES || message[0].toInt() != HandshakeWire.WELCOME) return Result.Bad
        val rp = message.copyOfRange(1, message.size)
        val sending = Sealer(sealKeys(pairing.key, nonce, rp, channel, "r2p"))
        val receiving = Opener(sealKeys(pairing.key, nonce, rp, channel, "p2r"))
        // Ready is message 0 of the remote's direction, so the session goes on from 1.
        val ready = sending.seal(ByteArray(0))
        return Result.Established(ready, SecureSession(sending, receiving))
    }
}

/**
 * The player's side of one connection: [receiveHello], answer, then [receiveReady]. [keyOf] gives the
 * key of a paired remote, or null for one the player does not know.
 */
class PlayerHandshake(
    private val channel: Channel,
    private val keyOf: (remoteId: String) -> ByteArray?,
    private val random: (Int) -> ByteArray = SystemCrypto::random,
) {
    sealed interface Answer {
        class Welcome(val message: ByteArray) : Answer

        class NotPaired(val message: ByteArray) : Answer

        data object Bad : Answer
    }

    private var welcomed: Welcomed? = null

    private class Welcomed(val sending: Sealer, val receiving: Opener)

    /** The id of the remote whose Hello was answered with a Welcome, null before that. */
    var remoteId: String? = null
        private set

    fun receiveHello(message: ByteArray): Answer {
        if (welcomed != null) return Answer.Bad
        if (message.size != 1 + ID_CHARS + NONCE_BYTES || message[0].toInt() != HandshakeWire.HELLO) return Answer.Bad
        val idBytes = message.copyOfRange(1, 1 + ID_CHARS)
        if (!isLowerHex(idBytes)) return Answer.Bad
        val id = idBytes.decodeToString()
        val key = keyOf(id) ?: return Answer.NotPaired(byteArrayOf(HandshakeWire.NOT_PAIRED.toByte()))
        val rr = message.copyOfRange(1 + ID_CHARS, message.size)
        val rp = random(NONCE_BYTES)
        welcomed = Welcomed(
            sending = Sealer(sealKeys(key, rr, rp, channel, "p2r")),
            receiving = Opener(sealKeys(key, rr, rp, channel, "r2p")),
        )
        remoteId = id
        return Answer.Welcome(byteArrayOf(HandshakeWire.WELCOME.toByte()) + rp)
    }

    /** The session when [message] is a genuine Ready, else null. It is taken once: a second call is null. */
    fun receiveReady(message: ByteArray): SecureSession? {
        val pending = welcomed ?: return null
        welcomed = null
        val plain = pending.receiving.open(message) ?: return null
        if (plain.isNotEmpty()) return null
        return SecureSession(pending.sending, pending.receiving)
    }
}
