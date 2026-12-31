package app.backseat.protocol.secure

/**
 * A P-256 key pair as plain bytes: [publicKey] is the uncompressed point `04 | X | Y` (65 bytes),
 * [privateKey] the scalar (32 bytes). Both are left-padded with zeros to their full length.
 */
class P256KeyPair(val publicKey: ByteArray, val privateKey: ByteArray)

/**
 * The few primitives the secure link needs, each taken from the platform's own library (the JVM's
 * providers on desktop and Android, CommonCrypto and Security on iOS). Nothing here is written by
 * hand, so the two sides can only disagree if a platform is wrong, and the tests pin each one to a
 * published vector.
 */
object SystemCrypto {
    private const val P256_POINT_BYTES = 65
    private const val P256_SCALAR_BYTES = 32
    private const val UNCOMPRESSED = 0x04.toByte()

    fun sha256(data: ByteArray): ByteArray = systemSha256(data)

    /** SHA-256 of something too large to hold: [Sha256.add] its parts in order, then [Sha256.digest] once. */
    fun sha256(): Sha256 = systemSha256()

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = systemHmacSha256(key, data)

    /**
     * AES-256 in counter mode, starting at the 16-byte [counterBlock]. Only its low 64 bits are
     * relied on to count up (big-endian): past their end the JVM carries into the high half and iOS
     * wraps to zero, so a caller must never let them wrap. Encrypting and decrypting are the same call.
     *
     * @throws IllegalArgumentException if [key] is not 32 bytes or [counterBlock] not 16.
     */
    fun aes256Ctr(key: ByteArray, counterBlock: ByteArray, data: ByteArray): ByteArray {
        require(key.size == 32) { "AES-256 needs a 32-byte key, was ${key.size}" }
        require(counterBlock.size == 16) { "the counter block is 16 bytes, was ${counterBlock.size}" }
        if (data.isEmpty()) return ByteArray(0)
        return systemAes256Ctr(key, counterBlock, data)
    }

    /** [count] bytes from the system's secure random source. */
    fun random(count: Int): ByteArray {
        require(count >= 0) { "count must not be negative, was $count" }
        return systemRandom(count)
    }

    /** A fresh key pair, kept only in memory. */
    fun p256Generate(): P256KeyPair = systemP256Generate()

    /**
     * The ECDH shared secret (the X coordinate, 32 bytes) of [own] and [peerPublicKey], or null when
     * [peerPublicKey] is not a valid uncompressed point: wrong length, wrong prefix, or not on the
     * curve. A point off the curve must never reach the agreement: it can leak the private key.
     *
     * @throws IllegalArgumentException if [own] does not have the sizes of a P-256 pair. That is the
     *   caller's bug, not something the peer sent, so it must not read as a refused peer.
     */
    fun p256SharedSecret(own: P256KeyPair, peerPublicKey: ByteArray): ByteArray? {
        require(own.publicKey.size == P256_POINT_BYTES) { "own public key must be $P256_POINT_BYTES bytes, was ${own.publicKey.size}" }
        require(own.privateKey.size == P256_SCALAR_BYTES) { "own private key must be $P256_SCALAR_BYTES bytes, was ${own.privateKey.size}" }
        if (peerPublicKey.size != P256_POINT_BYTES || peerPublicKey[0] != UNCOMPRESSED) return null
        return systemP256SharedSecret(own, peerPublicKey)?.takeIf { it.size == P256_SCALAR_BYTES }
    }
}

/**
 * HKDF with HMAC-SHA-256 (RFC 5869): extract with [salt], then expand with [info] to [length] bytes.
 * An empty [salt] means 32 zero bytes, as the RFC says.
 */
fun hkdfSha256(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
    require(length in 0..255 * 32) { "HKDF-SHA-256 gives 0 to ${255 * 32} bytes, asked for $length" }
    val prk = SystemCrypto.hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, secret)
    val out = ByteArray(length)
    var previous = ByteArray(0)
    var written = 0
    var counter = 1
    while (written < length) {
        previous = SystemCrypto.hmacSha256(prk, previous + info + counter.toByte())
        val take = minOf(previous.size, length - written)
        previous.copyInto(out, destinationOffset = written, endIndex = take)
        written += take
        counter++
    }
    return out
}

/**
 * True when [a] and [b] hold the same bytes. For equal lengths it looks at every byte whatever it
 * finds, so the time taken does not tell where a guessed tag or code first went wrong. Lengths are
 * not secret: different lengths return false at once.
 */
fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var difference = 0
    for (i in a.indices) difference = difference or (a[i].toInt() xor b[i].toInt())
    return difference == 0
}

// What each platform provides. The arguments are already checked by SystemCrypto.
internal expect fun systemSha256(data: ByteArray): ByteArray
internal expect fun systemHmacSha256(key: ByteArray, data: ByteArray): ByteArray
internal expect fun systemAes256Ctr(key: ByteArray, counterBlock: ByteArray, data: ByteArray): ByteArray
internal expect fun systemRandom(count: Int): ByteArray
internal expect fun systemP256Generate(): P256KeyPair

/** Null when the platform refuses [peerPublicKey] or the agreement fails. */
internal expect fun systemP256SharedSecret(own: P256KeyPair, peerPublicKey: ByteArray): ByteArray?

/** One running SHA-256; not thread-safe. */
interface Sha256 {
    fun add(data: ByteArray)

    /** The digest of everything added. Call it once, at the end. */
    fun digest(): ByteArray
}

internal expect fun systemSha256(): Sha256
