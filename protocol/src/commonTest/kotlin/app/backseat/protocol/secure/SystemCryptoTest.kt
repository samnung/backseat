package app.backseat.protocol.secure

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemCryptoTest {

    @Test fun sha256OfAbc() = assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", SystemCrypto.sha256("abc".encodeToByteArray()).toHex())

    @Test fun hmacRfc4231Case2() = assertEquals(
        "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
        SystemCrypto.hmacSha256("Jefe".encodeToByteArray(), "what do ya want for nothing?".encodeToByteArray()).toHex())

    @Test fun hkdfRfc5869Case1() = assertEquals(
        "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
        hkdfSha256(ByteArray(22) { 0x0b }, hex("000102030405060708090a0b0c"), hex("f0f1f2f3f4f5f6f7f8f9"), 42).toHex())

    @Test fun hkdfRfc5869Case3() {   // RFC: no salt means 32 zero bytes
        val okm = "8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"
        assertEquals(okm, hkdfSha256(ByteArray(22) { 0x0b }, ByteArray(32), ByteArray(0), 42).toHex())
        assertEquals(okm, hkdfSha256(ByteArray(22) { 0x0b }, ByteArray(0), ByteArray(0), 42).toHex())
    }

    // NIST SP 800-38A, F.5.5 (CTR-AES256.Encrypt), first two blocks.
    private val ctrKey = hex("603deb1015ca71be2b73aef0857d77811f352c073b6108d72d9810a30914dff4")
    private val ctrBlock = hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff")
    private val ctrPlain = hex("6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51")
    private val ctrCipher = "601ec313775789a5b7a7f504bbf3d228f443e3ca4d62b59aca84e990cacaf5c5"

    @Test fun aesCtrSp80038aF55() {
        assertEquals(ctrCipher, SystemCrypto.aes256Ctr(ctrKey, ctrBlock, ctrPlain).toHex())
        assertEquals(ctrPlain.toHex(), SystemCrypto.aes256Ctr(ctrKey, ctrBlock, hex(ctrCipher)).toHex())
        assertEquals(ctrCipher.take(40), SystemCrypto.aes256Ctr(ctrKey, ctrBlock, ctrPlain.copyOf(20)).toHex()) // a part block
        assertEquals(0, SystemCrypto.aes256Ctr(ctrKey, ctrBlock, ByteArray(0)).size)
        assertFailsWith<IllegalArgumentException> { SystemCrypto.aes256Ctr(ctrKey.copyOf(16), ctrBlock, ctrPlain) }
    }
    // RFC 5903, 8.1
    private val i = hex("c88f01f510d9ac3f70a292daa2316de544e9aab8afe84049c62a9c57862d1433")
    private val gi = hex("04 dad0b65394221cf9b051e1feca5787d098dfe637fc90b9ef945d0c3772581180 5271a0461cdb8252d61f1c456fa3e59ab1f45b33accf5f58389e0577b8990bb3")
    private val r = hex("c6ef9c5d78ae012a011164acb397ce2088685d8f06bf9be0b283ab46476bee53")
    private val gr = hex("04 d12dfb5289c8d4f81208b70270398c342296970a0bccb74c736fc7554494bf63 56fbf3ca366cc23e8157854c13c58d6aac23f046ada30f8353e74f33039872ab")
    private val z = "d6840f6b42f6edafd13116e0e12565202fef8e9ece7dce03812464d04b9442de"

    @Test fun ecdhRfc5903() {
        assertEquals(z, SystemCrypto.p256SharedSecret(P256KeyPair(gi, i), gr)!!.toHex())
        assertEquals(z, SystemCrypto.p256SharedSecret(P256KeyPair(gr, r), gi)!!.toHex())
    }

    @Test fun generatedPairsAgree() {
        val a = SystemCrypto.p256Generate(); val b = SystemCrypto.p256Generate()
        assertEquals(65, a.publicKey.size); assertEquals(4, a.publicKey[0].toInt()); assertEquals(32, a.privateKey.size)
        val ab = SystemCrypto.p256SharedSecret(a, b.publicKey)!!
        assertEquals(32, ab.size)
        assertContentEquals(ab, SystemCrypto.p256SharedSecret(b, a.publicKey))
        assertFalse(a.privateKey.contentEquals(b.privateKey))
    }

    @Test fun aPointThatIsNotOnTheCurveIsRefused() {
        val own = P256KeyPair(gi, i)
        assertNull(SystemCrypto.p256SharedSecret(own, gr.copyOf().also { it[64] = (it[64] + 1).toByte() }))
        assertNull(SystemCrypto.p256SharedSecret(own, gr.copyOf(64)))
        assertNull(SystemCrypto.p256SharedSecret(own, gr.copyOf().also { it[0] = 2 }))
        assertNull(SystemCrypto.p256SharedSecret(own, ByteArray(65).also { it[0] = 4 })) // (0, 0)
        // (0, y) on the curve, but written with x = p: a coordinate must be below p.
        assertNull(SystemCrypto.p256SharedSecret(own, hex("04 ffffffff00000001000000000000000000000000ffffffffffffffffffffffff 66485c780e2f83d72433bd5d84a06bb6541c2af31dae871728bf856a174f93f4")))
    }

    @Test fun aWrongOwnKeyPairIsTheCallersBug() {
        assertFailsWith<IllegalArgumentException> { SystemCrypto.p256SharedSecret(P256KeyPair(gi, i.copyOf(31)), gr) }
        assertFailsWith<IllegalArgumentException> { SystemCrypto.p256SharedSecret(P256KeyPair(gi.copyOf(64), i), gr) }
    }

    @Test fun randomIsRandom() {
        assertEquals(32, SystemCrypto.random(32).size)
        assertFalse(SystemCrypto.random(32).contentEquals(SystemCrypto.random(32)))
    }

    @Test fun constantTimeEqualsComparesContentAndLength() {
        assertTrue(constantTimeEquals(hex("0102"), hex("0102")))
        assertFalse(constantTimeEquals(hex("0102"), hex("0103")))
        assertFalse(constantTimeEquals(hex("0102"), hex("010203")))
        assertTrue(constantTimeEquals(ByteArray(0), ByteArray(0)))
    }
}
