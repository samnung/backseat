package app.backseat.child.pairing

import app.backseat.child.core.FakeStore
import app.backseat.protocol.secure.PairingWire
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRegistryTest {

    private val store = FakeStore()
    private val registry = RemoteRegistry(store, wallClock = { NOW })

    private val key = ByteArray(32) { it.toByte() }

    @Test fun anAddedRemoteShowsInTheListAndTheStore() {
        val added = registry.add(DAD, "iPhone", key)
        assertEquals(DAD, added.id)
        assertEquals("iPhone", added.name)
        assertEquals(NOW, added.addedAtMs)
        assertArrayEquals(key, added.key)
        assertEquals(listOf(DAD), registry.remotes.value.map { it.id })
        assertEquals(listOf(DAD), store.remotes.map { it.id })
        assertArrayEquals(key, registry.keyOf(DAD))
    }

    @Test fun theListSurvivesARestart() {
        registry.add(DAD, "iPhone", key)
        registry.add(MUM, "Android phone", key)
        val restarted = RemoteRegistry(store)
        assertEquals(listOf(DAD, MUM), restarted.remotes.value.map { it.id })
        assertEquals("Android phone", restarted.remotes.value[1].name)
        assertArrayEquals(key, restarted.keyOf(MUM))
    }

    @Test fun anUnknownRemoteHasNoKey() {
        registry.add(DAD, "iPhone", key)
        assertNull(registry.keyOf(MUM))
    }

    @Test fun removeTakesOneOut() {
        registry.add(DAD, "iPhone", key)
        registry.add(MUM, "Android phone", key)
        registry.remove(DAD)
        assertEquals(listOf(MUM), registry.remotes.value.map { it.id })
        assertEquals(listOf(MUM), store.remotes.map { it.id })
        assertNull(registry.keyOf(DAD))
    }

    @Test fun removeAllTakesAllOut() {
        registry.add(DAD, "iPhone", key)
        registry.add(MUM, "Android phone", key)
        registry.removeAll()
        assertTrue(registry.remotes.value.isEmpty())
        assertTrue(store.remotes.isEmpty())
        assertNull(registry.keyOf(MUM))
    }

    @Test fun thePlayerIdIsKept() {
        val again = RemoteRegistry(store)
        assertEquals(registry.playerId, again.playerId)
        assertTrue(PairingWire.isId(registry.playerId))
    }

    private companion object {
        const val NOW = 1_765_000_000_000L
        const val DAD = "0123456789abcdef"
        const val MUM = "fedcba9876543210"
    }
}
