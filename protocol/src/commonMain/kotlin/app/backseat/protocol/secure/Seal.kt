package app.backseat.protocol.secure

/** Bytes of a message's tag: HMAC-SHA-256 cut to this length. */
const val SEAL_TAG_BYTES = 16

/** The two keys of one direction: [enc] hides the message, [mac] vouches for it. Each is 32 bytes. */
class SealKeys(val enc: ByteArray, val mac: ByteArray) {
    init {
        require(enc.size == 32) { "the encryption key is 32 bytes, was ${enc.size}" }
        require(mac.size == 32) { "the authentication key is 32 bytes, was ${mac.size}" }
    }
}

// The number goes in the high half of the counter block, so the cipher's own counting, which only
// uses the low half, never meets the next message's number.
private fun counterBlock(number: Long): ByteArray {
    val block = ByteArray(16)
    for (i in 0 until 8) block[i] = (number ushr (56 - 8 * i)).toByte()
    return block
}

private fun numberBytes(number: Long): ByteArray = counterBlock(number).copyOf(8)

private fun tagOf(keys: SealKeys, number: Long, cipher: ByteArray): ByteArray =
    SystemCrypto.hmacSha256(keys.mac, numberBytes(number) + cipher).copyOf(SEAL_TAG_BYTES)

/**
 * Seals the messages of one direction: cipher text, then a tag over the message's number and the
 * cipher text. The number is never sent; both ends count it. Not thread-safe: one sender at a time.
 */
class Sealer(private val keys: SealKeys, first: Long = 0) {
    private var number = first

    init {
        require(first >= 0) { "message numbers start at 0 or more, was $first" }
    }

    fun seal(plain: ByteArray): ByteArray {
        val cipher = SystemCrypto.aes256Ctr(keys.enc, counterBlock(number), plain)
        val sealed = cipher + tagOf(keys, number, cipher)
        number++
        return sealed
    }
}

/**
 * Opens the messages of one direction, in the order they were sealed. A message that does not verify
 * (changed, replayed, skipped ahead, or from another key) is null and leaves the number where it was,
 * so the next genuine message still opens. Not thread-safe: one receiver at a time.
 */
class Opener(private val keys: SealKeys, first: Long = 0) {
    private var number = first

    init {
        require(first >= 0) { "message numbers start at 0 or more, was $first" }
    }

    fun open(sealed: ByteArray): ByteArray? {
        if (sealed.size < SEAL_TAG_BYTES) return null
        val cipher = sealed.copyOfRange(0, sealed.size - SEAL_TAG_BYTES)
        val tag = sealed.copyOfRange(sealed.size - SEAL_TAG_BYTES, sealed.size)
        if (!constantTimeEquals(tag, tagOf(keys, number, cipher))) return null
        val plain = SystemCrypto.aes256Ctr(keys.enc, counterBlock(number), cipher)
        number++
        return plain
    }
}
