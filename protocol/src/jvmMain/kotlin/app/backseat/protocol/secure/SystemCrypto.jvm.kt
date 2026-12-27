package app.backseat.protocol.secure

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// Only classes Android has had since API 26: the Android apps run this same code.

private const val CURVE = "secp256r1"
private const val COORDINATE_BYTES = 32

private val secureRandom = SecureRandom()

/** P-256 as the provider knows it, so keys built from bytes match the ones it generates. */
private val p256: ECParameterSpec by lazy {
    AlgorithmParameters.getInstance("EC")
        .apply { init(ECGenParameterSpec(CURVE)) }
        .getParameterSpec(ECParameterSpec::class.java)
}

internal actual fun systemSha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

internal actual fun systemHmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    // SecretKeySpec refuses an empty key. HMAC pads the key with zeros to the block size anyway, so
    // one zero byte is the same key.
    val keySpec = SecretKeySpec(if (key.isEmpty()) ByteArray(1) else key, "HmacSHA256")
    return Mac.getInstance("HmacSHA256").run {
        init(keySpec)
        doFinal(data)
    }
}

internal actual fun systemAes256Ctr(key: ByteArray, counterBlock: ByteArray, data: ByteArray): ByteArray =
    Cipher.getInstance("AES/CTR/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counterBlock))
        doFinal(data)
    }

internal actual fun systemRandom(count: Int): ByteArray = ByteArray(count).also { secureRandom.nextBytes(it) }

internal actual fun systemP256Generate(): P256KeyPair {
    val pair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec(CURVE), secureRandom)
        generateKeyPair()
    }
    val point = (pair.public as ECPublicKey).w
    val scalar = (pair.private as ECPrivateKey).s
    return P256KeyPair(
        publicKey = byteArrayOf(0x04) + point.affineX.toFixed() + point.affineY.toFixed(),
        privateKey = scalar.toFixed(),
    )
}

internal actual fun systemP256SharedSecret(own: P256KeyPair, peerPublicKey: ByteArray): ByteArray? {
    val x = BigInteger(1, peerPublicKey.copyOfRange(1, 1 + COORDINATE_BYTES))
    val y = BigInteger(1, peerPublicKey.copyOfRange(1 + COORDINATE_BYTES, 1 + 2 * COORDINATE_BYTES))
    // Not every provider checks a received point, and one off the curve can leak the private key.
    if (!isOnCurve(x, y)) return null
    return try {
        val keys = KeyFactory.getInstance("EC")
        val peer = keys.generatePublic(ECPublicKeySpec(ECPoint(x, y), p256))
        val private = keys.generatePrivate(ECPrivateKeySpec(BigInteger(1, own.privateKey), p256))
        KeyAgreement.getInstance("ECDH").run {
            init(private)
            doPhase(peer, true)
            generateSecret()
        }
    } catch (_: Exception) {
        null
    }
}

/** `0 <= x, y < p` and `y² = x³ + ax + b (mod p)`, with the curve's numbers from the provider. */
private fun isOnCurve(x: BigInteger, y: BigInteger): Boolean {
    val curve = p256.curve
    val p = (curve.field as ECFieldFp).p
    if (x >= p || y >= p) return false // never negative: read as unsigned
    val left = y.multiply(y).mod(p)
    val right = x.multiply(x).multiply(x).add(curve.a.multiply(x)).add(curve.b).mod(p)
    return left == right
}

/** The unsigned value in exactly 32 bytes, left-padded with zeros. */
private fun BigInteger.toFixed(): ByteArray {
    val bytes = toByteArray() // may carry a sign byte, or be short
    return when {
        bytes.size == COORDINATE_BYTES -> bytes
        bytes.size > COORDINATE_BYTES -> bytes.copyOfRange(bytes.size - COORDINATE_BYTES, bytes.size)
        else -> ByteArray(COORDINATE_BYTES - bytes.size) + bytes
    }
}

internal actual fun systemSha256(): Sha256 = object : Sha256 {
    private val sha = MessageDigest.getInstance("SHA-256")
    override fun add(data: ByteArray) = sha.update(data)
    override fun digest(): ByteArray = sha.digest()
}
