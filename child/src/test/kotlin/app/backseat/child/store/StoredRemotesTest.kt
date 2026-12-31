package app.backseat.child.store

import app.backseat.child.pairing.PairedRemote
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoredRemotesTest {

    /** Wraps by putting a mark in front and turning every byte; either side fails on demand. */
    private class FakeVault : KeyVault {
        var failWrap = false
        var failUnwrap = false

        override fun wrap(plain: ByteArray): ByteArray? =
            if (failWrap) null else byteArrayOf(MARK) + ByteArray(plain.size) { plain[it].toInt().inv().toByte() }

        override fun unwrap(wrapped: ByteArray): ByteArray? {
            if (failUnwrap || wrapped.firstOrNull() != MARK) return null
            return ByteArray(wrapped.size - 1) { wrapped[it + 1].toInt().inv().toByte() }
        }

        companion object {
            const val MARK: Byte = 0x5A
        }
    }

    private val vault = FakeVault()
    private val logs = mutableListOf<String>()
    private val stored = StoredRemotes(vault) { logs += it }

    private val dad = PairedRemote("0123456789abcdef", "iPhone", 1_765_000_000_000, ByteArray(32) { it.toByte() })
    private val mum = PairedRemote("fedcba9876543210", "Android phone", 1_765_000_100_000, ByteArray(32) { (7 * it).toByte() })

    @Test fun aListRoundTripsThroughTheVault() {
        val text = checkNotNull(stored.write(listOf(dad, mum)))
        // Nothing of the list is readable without the vault.
        assertTrue(dad.id !in text && "iPhone" !in text)
        val back = stored.read(text)
        assertEquals(listOf(dad.id, mum.id), back.map { it.id })
        assertEquals(listOf("iPhone", "Android phone"), back.map { it.name })
        assertEquals(listOf(dad.addedAtMs, mum.addedAtMs), back.map { it.addedAtMs })
        assertArrayEquals(mum.key, back[1].key)
        assertTrue(logs.isEmpty())
    }

    @Test fun nothingStoredReadsAsEmpty() {
        assertTrue(stored.read(null).isEmpty())
        assertTrue(logs.isEmpty())
    }

    @Test fun aListTheVaultCannotOpenReadsAsEmpty() {
        val text = stored.write(listOf(dad))
        vault.failUnwrap = true
        assertTrue(stored.read(text).isEmpty())
        assertEquals(1, logs.size)
    }

    @Test fun textThatIsNotBase64ReadsAsEmpty() {
        assertTrue(stored.read("not base64 at all!").isEmpty())
        assertEquals(1, logs.size)
    }

    @Test fun aListTheVaultCannotWrapRemovesTheStoredOne() {
        // The stored list may hold a remote just removed: it must not come back after a restart.
        vault.failWrap = true
        assertNull(stored.write(listOf(mum)))
        assertEquals(1, logs.size)
    }

    @Test fun anEmptyListRemovesTheStoredOneWithoutTheVault() {
        vault.failWrap = true
        assertNull(stored.write(emptyList()))
        assertTrue(logs.isEmpty())
    }
}
