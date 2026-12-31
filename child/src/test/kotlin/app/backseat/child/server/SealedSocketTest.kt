package app.backseat.child.server

import app.backseat.child.pairing.PairedRemote
import app.backseat.protocol.secure.Channel
import app.backseat.protocol.secure.Pairing
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.PlayerHandshake
import app.backseat.protocol.secure.RemoteHandshake
import app.backseat.protocol.secure.SystemCrypto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One session socket's sending and its tie to the registry, without a network. */
@OptIn(ExperimentalCoroutinesApi::class)
class SealedSocketTest {

    private val id = PairingWire.newId()
    private val key = SystemCrypto.random(32)

    // Both ends of one session, from a real handshake in memory.
    private val remoteEnd: RemoteHandshake.Result.Established
    private val playerEnd = PlayerHandshake(Channel.Control, { if (it == id) key.copyOf() else null })

    init {
        val remote = RemoteHandshake(Pairing("a1b2c3d4e5f60718", id, key), Channel.Control)
        val welcome = playerEnd.receiveHello(remote.hello()) as PlayerHandshake.Answer.Welcome
        remoteEnd = remote.receive(welcome.message) as RemoteHandshake.Result.Established
    }

    private val session = checkNotNull(playerEnd.receiveReady(remoteEnd.ready))

    /** Review Focus 1: a second sender comes while the first one's message waits at the wire. */
    @Test fun sealingAndSendingAreOneStep() = runTest {
        val gate = CompletableDeferred<Unit>()
        val wire = mutableListOf<ByteArray>()
        var first = true
        val socket = SealedSocket(
            write = { sealed ->
                if (first) {
                    first = false
                    gate.await()
                }
                wire += sealed
            },
            session = session,
            remoteId = id,
            key = key,
        )
        launch { socket.send("state".encodeToByteArray()) }
        runCurrent() // sealed, and held at the wire
        launch { socket.send("thumbnail".encodeToByteArray()) }
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()
        // The remote opens them in the order they arrive; a message numbered out of order does not open.
        val opened = wire.map { remoteEnd.session.open(it)?.decodeToString() }
        assertEquals(listOf("state", "thumbnail"), opened)
    }

    @Test fun pairedOnlyWhileTheRegistryHoldsTheSameIdAndKey() {
        val socket = SealedSocket(write = {}, session = session, remoteId = id, key = key)
        val other = PairedRemote(PairingWire.newId(), "B", 0, SystemCrypto.random(32))
        assertTrue(socket.isPairedIn(listOf(other, PairedRemote(id, "A", 0, key.copyOf()))))
        assertFalse("removed", socket.isPairedIn(listOf(other)))
        assertFalse("forgotten with all", socket.isPairedIn(emptyList()))
        assertFalse("paired again", socket.isPairedIn(listOf(PairedRemote(id, "A", 0, SystemCrypto.random(32)))))
    }
}
