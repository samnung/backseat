@file:OptIn(ExperimentalForeignApi::class)

package app.backseat.protocol.secure

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCryptorCreateWithMode
import platform.CoreCrypto.CCCryptorFinal
import platform.CoreCrypto.CCCryptorRefVar
import platform.CoreCrypto.CCCryptorRelease
import platform.CoreCrypto.CCCryptorUpdate
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCEncrypt
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.CoreCrypto.kCCModeCTR
import platform.CoreCrypto.kCCModeOptionCTR_BE
import platform.CoreCrypto.kCCSuccess
import platform.CoreCrypto.ccNoPadding
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecKeyCopyExternalRepresentation
import platform.Security.SecKeyCopyKeyExchangeResult
import platform.Security.SecKeyCreateRandomKey
import platform.Security.SecKeyCreateWithData
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecAttrIsPermanent
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPrivate
import platform.Security.kSecAttrKeyClassPublic
import platform.Security.kSecAttrKeySizeInBits
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecKeyAlgorithmECDHKeyExchangeStandard
import platform.Security.kSecRandomDefault

// CommonCrypto and Security, both bundled with Kotlin/Native. Every Core Foundation object made here
// is released before the function returns; errors are not asked for, so there are none to release.

private const val COORDINATE_BYTES = 32
private const val POINT_BYTES = 1 + 2 * COORDINATE_BYTES

internal actual fun systemSha256(data: ByteArray): ByteArray {
    val digest = ByteArray(CC_SHA256_DIGEST_LENGTH)
    data.withPointer { input ->
        digest.usePinned { CC_SHA256(input, data.size.convert(), it.addressOf(0).reinterpret()) }
    }
    return digest
}

internal actual fun systemHmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = ByteArray(CC_SHA256_DIGEST_LENGTH)
    key.withPointer { k ->
        data.withPointer { d ->
            mac.usePinned { CCHmac(kCCHmacAlgSHA256.convert(), k, key.size.convert(), d, data.size.convert(), it.addressOf(0)) }
        }
    }
    return mac
}

internal actual fun systemAes256Ctr(key: ByteArray, counterBlock: ByteArray, data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    memScoped {
        val cryptor = alloc<CCCryptorRefVar>()
        val created = key.withPointer { k ->
            counterBlock.withPointer { iv ->
                CCCryptorCreateWithMode(
                    kCCEncrypt.convert(), kCCModeCTR.convert(), kCCAlgorithmAES.convert(), ccNoPadding.convert(),
                    iv, k, key.size.convert(), null, 0.convert(), 0, kCCModeOptionCTR_BE.convert(), cryptor.ptr,
                )
            }
        }
        check(created == kCCSuccess) { "CCCryptorCreateWithMode failed: $created" }
        try {
            val moved = alloc<ULongVar>()
            val finalMoved = alloc<ULongVar>()
            val status = data.withPointer { input ->
                out.usePinned { output ->
                    val updated = CCCryptorUpdate(cryptor.value, input, data.size.convert(), output.addressOf(0), out.size.convert(), moved.ptr)
                    if (updated != kCCSuccess) return@usePinned updated
                    // CTR is a stream: everything comes out of the update, the final adds nothing. Its
                    // place may be just past the end (room 0), which addressOf would refuse.
                    CCCryptorFinal(cryptor.value, output.addressOf(0) + moved.value.toLong(), out.size.toULong() - moved.value, finalMoved.ptr)
                }
            }
            check(status == kCCSuccess) { "AES-CTR failed: $status" }
            check(moved.value + finalMoved.value == data.size.toULong()) { "AES-CTR gave ${moved.value + finalMoved.value} of ${data.size} bytes" }
        } finally {
            CCCryptorRelease(cryptor.value)
        }
    }
    return out
}

internal actual fun systemRandom(count: Int): ByteArray {
    val bytes = ByteArray(count)
    if (count == 0) return bytes
    val status = bytes.usePinned { SecRandomCopyBytes(kSecRandomDefault, count.convert(), it.addressOf(0)) }
    check(status == errSecSuccess) { "SecRandomCopyBytes failed: $status" }
    return bytes
}

internal actual fun systemP256Generate(): P256KeyPair {
    val key = memScoped {
        val bits = alloc<IntVar>().apply { value = 256 }
        val size = checkNotNull(CFNumberCreate(null, kCFNumberIntType, bits.ptr))
        size.releasing {
            dictionary(
                kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
                kSecAttrKeySizeInBits to size,
                kSecAttrIsPermanent to kCFBooleanFalse,
            ).releasing { SecKeyCreateRandomKey(it, null) }
        }
    }
    checkNotNull(key) { "SecKeyCreateRandomKey failed" }
    // An EC private key's external form is 04 | X | Y | K.
    val external = key.releasing { checkNotNull(SecKeyCopyExternalRepresentation(it, null)) { "SecKeyCopyExternalRepresentation failed" } }
    val bytes = external.releasing { it.toByteArray() }
    check(bytes.size == POINT_BYTES + COORDINATE_BYTES) { "unexpected private key form: ${bytes.size} bytes" }
    return P256KeyPair(publicKey = bytes.copyOf(POINT_BYTES), privateKey = bytes.copyOfRange(POINT_BYTES, bytes.size))
}

internal actual fun systemP256SharedSecret(own: P256KeyPair, peerPublicKey: ByteArray): ByteArray? {
    // SecKeyCreateWithData refuses a point that is not on the curve; the tests hold it to that.
    val private = importKey(own.publicKey + own.privateKey, kSecAttrKeyClassPrivate) ?: return null
    return private.releasing {
        val peer = importKey(peerPublicKey, kSecAttrKeyClassPublic) ?: return@releasing null
        peer.releasing {
            dictionary().releasing { parameters ->
                SecKeyCopyKeyExchangeResult(private, kSecKeyAlgorithmECDHKeyExchangeStandard, peer, parameters, null)
                    ?.releasing { it.toByteArray() }
            }
        }
    }
}

/** A P-256 key from its external form, or null when Security refuses it. */
private fun importKey(external: ByteArray, keyClass: CFTypeRef?) = memScoped {
    val bits = alloc<IntVar>().apply { value = 256 }
    val size = checkNotNull(CFNumberCreate(null, kCFNumberIntType, bits.ptr))
    size.releasing {
        dictionary(
            kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeyClass to keyClass,
            kSecAttrKeySizeInBits to size,
        ).releasing { attributes ->
            external.toCFData().releasing { SecKeyCreateWithData(it, attributes, null) }
        }
    }
}

/** A new dictionary of Core Foundation objects; it retains its keys and values, the caller releases it. */
private fun dictionary(vararg entries: Pair<CFTypeRef?, CFTypeRef?>): CFDictionaryRef {
    val dictionary = checkNotNull(
        CFDictionaryCreateMutable(null, entries.size.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr),
    )
    for ((key, value) in entries) CFDictionaryAddValue(dictionary, key, value)
    return dictionary
}

/** Runs [block], then releases this object whatever happens. */
private inline fun <T : CPointer<*>, R> T.releasing(block: (T) -> R): R =
    try {
        block(this)
    } finally {
        CFRelease(this)
    }

/** A copy of these bytes as CFData; the caller releases it. */
private fun ByteArray.toCFData(): CFDataRef = checkNotNull(withPointer { CFDataCreate(null, it.reinterpret(), size.convert()) })

private fun CFDataRef.toByteArray(): ByteArray {
    val length = CFDataGetLength(this).toInt()
    if (length == 0) return ByteArray(0)
    return checkNotNull(CFDataGetBytePtr(this)).reinterpret<ByteVar>().readBytes(length)
}

/**
 * Pins the array for the length of [block] and passes its first byte. An empty array has no first
 * byte, so it passes a pinned spare one instead: the length given beside it is 0 anyway.
 */
private inline fun <R> ByteArray.withPointer(block: (CPointer<ByteVar>) -> R): R =
    (if (isEmpty()) ByteArray(1) else this).usePinned { block(it.addressOf(0)) }

/** The context is a plain struct without pointers into itself, so it can live in an array between calls. */
internal actual fun systemSha256(): Sha256 = object : Sha256 {
    private val context = ByteArray(sizeOf<CC_SHA256_CTX>().toInt())

    init {
        withContext { CC_SHA256_Init(it) }
    }

    private inline fun withContext(use: (CPointer<CC_SHA256_CTX>) -> Unit) = context.usePinned { use(it.addressOf(0).reinterpret()) }

    override fun add(data: ByteArray) = withContext { sha -> data.withPointer { CC_SHA256_Update(sha, it, data.size.convert()) } }

    override fun digest(): ByteArray {
        val digest = ByteArray(CC_SHA256_DIGEST_LENGTH)
        withContext { sha -> digest.usePinned { CC_SHA256_Final(it.addressOf(0).reinterpret(), sha) } }
        return digest
    }
}
