package app.backseat.protocol.secure

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SessionTest {
    private val pairing = Pairing("00112233445566ff", "a1b2c3d4e5f60718", ByteArray(32) { 0x11 })
    private val remoteRandom = { n: Int -> ByteArray(n) { 0xaa.toByte() } }
    private val playerRandom = { n: Int -> ByteArray(n) { 0xbb.toByte() } }
    private val keyOf = { id: String -> if (id == pairing.remoteId) pairing.key else null }

    private fun player(channel: Channel = Channel.Control, random: (Int) -> ByteArray = playerRandom) =
        PlayerHandshake(channel, keyOf, random)

    private fun remote(channel: Channel = Channel.Control, p: Pairing = pairing) =
        RemoteHandshake(p, channel, remoteRandom)

    /** Runs a whole handshake and returns both sessions. */
    private fun connect(): Pair<SecureSession, SecureSession> {
        val r = remote()
        val p = player()
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(r.hello()))
        val established = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message))
        return established.session to assertNotNull(p.receiveReady(established.ready))
    }

    @Test
    fun readyHasTheKeysOfTheSpec() {
        val r = remote()
        val p = player()
        val hello = r.hello()
        assertEquals("10" + "a1b2c3d4e5f60718".encodeToByteArray().toHex() + "aa".repeat(32), hello.toHex())
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(hello))
        assertEquals("11" + "bb".repeat(32), welcome.message.toHex())
        val established = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message))
        assertEquals("d3b6dda4346809f8db037ceea88c3f4f", established.ready.toHex())
        assertEquals("a1b2c3d4e5f60718", p.remoteId)
        val session = assertNotNull(p.receiveReady(established.ready))
        assertEquals("26b6a46cd7b7452dd6e89f7f75500e7c7293", session.seal("hi".encodeToByteArray()).toHex())
    }

    @Test
    fun bothEndsTalkAfterTheHandshake() {
        val (remoteSession, playerSession) = connect()
        repeat(4) { i ->
            val up = "request $i".encodeToByteArray()
            assertContentEquals(up, playerSession.open(remoteSession.seal(up)))
        }
        repeat(4) { i ->
            val down = "reply $i".encodeToByteArray()
            assertContentEquals(down, remoteSession.open(playerSession.seal(down)))
        }
    }

    @Test
    fun anUnknownRemoteIsNotPaired() {
        val stranger = Pairing(pairing.playerId, "0f0e0d0c0b0a0908", pairing.key)
        val r = remote(p = stranger)
        val p = player()
        val answer = assertIs<PlayerHandshake.Answer.NotPaired>(p.receiveHello(r.hello()))
        assertEquals("12", answer.message.toHex())
        assertIs<RemoteHandshake.Result.NotPaired>(r.receive(answer.message))
        assertNull(p.remoteId)
    }

    @Test
    fun aWrongKeyFailsAtReady() {
        val r = remote()
        val p = PlayerHandshake(Channel.Control, { ByteArray(32) { 0x22 } }, playerRandom)
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(r.hello()))
        val established = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message))
        assertNull(p.receiveReady(established.ready))
    }

    @Test
    fun aReplayedHandshakeFails() {
        val r = remote()
        val p = player()
        val hello = r.hello()
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(hello))
        val ready = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message)).ready
        val fresh = player(random = { n -> ByteArray(n) { 0xcc.toByte() } })
        assertIs<PlayerHandshake.Answer.Welcome>(fresh.receiveHello(hello))
        assertNull(fresh.receiveReady(ready))
    }

    @Test
    fun channelsDoNotShareKeys() {
        val r = remote(Channel.Camera)
        val p = player(Channel.Control)
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(r.hello()))
        val ready = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message)).ready
        assertNull(p.receiveReady(ready))
    }

    @Test
    fun readyBeforeWelcomeOrTwiceIsNull() {
        val r = remote()
        val p = player()
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(r.hello()))
        val ready = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message)).ready
        assertNull(player().receiveReady(ready))
        assertNotNull(p.receiveReady(ready))
        assertNull(p.receiveReady(ready))
    }

    @Test
    fun malformedMessagesAreBad() {
        val hello = remote().hello()
        assertIs<PlayerHandshake.Answer.Bad>(player().receiveHello(hello.copyOf(hello.size - 1)))
        assertIs<PlayerHandshake.Answer.Bad>(player().receiveHello(hello + 0))
        assertIs<PlayerHandshake.Answer.Bad>(player().receiveHello(ByteArray(0)))
        assertIs<PlayerHandshake.Answer.Bad>(player().receiveHello(hello.copyOf().also { it[0] = 0x11 }))
        // Upper case, a non-hex letter and a non-ASCII byte are not an id.
        for (bad in listOf("A1B2C3D4E5F60718", "g1b2c3d4e5f60718", "a1b2c3d4e5f6071é")) {
            val message = byteArrayOf(0x10) + bad.encodeToByteArray().copyOf(16) + ByteArray(32)
            assertIs<PlayerHandshake.Answer.Bad>(player().receiveHello(message), bad)
        }

        val r = remote()
        r.hello()
        val welcome = byteArrayOf(0x11) + ByteArray(32)
        assertIs<RemoteHandshake.Result.Bad>(r.receive(welcome.copyOf(welcome.size - 1)))
        assertIs<RemoteHandshake.Result.Bad>(r.receive(welcome + 0))
        assertIs<RemoteHandshake.Result.Bad>(r.receive(ByteArray(0)))
        assertIs<RemoteHandshake.Result.Bad>(r.receive(byteArrayOf(0x12, 0)))
    }

    @Test
    fun handshakeTypesAreRecognised() {
        assertEquals(true, HandshakeWire.isHandshake(byteArrayOf(0x10)))
        assertEquals(true, HandshakeWire.isHandshake(byteArrayOf(0x12)))
        assertEquals(false, HandshakeWire.isHandshake(byteArrayOf(0x01)))
        assertEquals(false, HandshakeWire.isHandshake(ByteArray(0)))
    }

    @Test
    fun aPairingRefusesAKeyOfTheWrongSize() {
        assertFailsWith<IllegalArgumentException> { Pairing(pairing.playerId, pairing.remoteId, ByteArray(31)) }
    }

    @Test
    fun aPairingRefusesIdsThatAreNotLowercaseHex() {
        val key = ByteArray(32)
        for (bad in listOf("a", "A1B2C3D4E5F60718", "g1b2c3d4e5f60718", "a1b2c3d4e5f607180")) {
            assertFailsWith<IllegalArgumentException> { Pairing(bad, pairing.remoteId, key) }
            assertFailsWith<IllegalArgumentException> { Pairing(pairing.playerId, bad, key) }
        }
    }

    @Test
    fun aSecondHelloIsBadAlsoAfterReady() {
        val r = remote()
        val p = player()
        val hello = r.hello()
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(hello))
        assertIs<PlayerHandshake.Answer.Bad>(p.receiveHello(hello))
        val ready = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message)).ready
        assertNotNull(p.receiveReady(ready))
        assertIs<PlayerHandshake.Answer.Bad>(p.receiveHello(hello))
        assertEquals("a1b2c3d4e5f60718", p.remoteId)

        val unknown = PlayerHandshake(Channel.Control, { null }, playerRandom)
        assertIs<PlayerHandshake.Answer.NotPaired>(unknown.receiveHello(hello))
        assertIs<PlayerHandshake.Answer.Bad>(unknown.receiveHello(hello))
    }

    @Test
    fun aFailedReadyEndsTheHandshake() {
        val r = remote()
        val p = player()
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(r.hello()))
        val ready = assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message)).ready
        assertNull(p.receiveReady(ByteArray(16)))
        assertNull(p.receiveReady(ready))
    }

    @Test
    fun theRemoteTakesOneAnswerOnly() {
        val r = remote()
        val p = player()
        val welcome = assertIs<PlayerHandshake.Answer.Welcome>(p.receiveHello(r.hello()))
        assertIs<RemoteHandshake.Result.Established>(r.receive(welcome.message))
        assertIs<RemoteHandshake.Result.Bad>(r.receive(welcome.message))

        val r2 = remote()
        r2.hello()
        assertIs<RemoteHandshake.Result.NotPaired>(r2.receive(byteArrayOf(0x12)))
        assertIs<RemoteHandshake.Result.Bad>(r2.receive(welcome.message))
    }

    @Test
    fun aShortRandomSourceIsRefused() {
        assertFailsWith<IllegalStateException> { RemoteHandshake(pairing, Channel.Control) { ByteArray(it - 1) }.hello() }
        val hello = remote().hello()
        assertFailsWith<IllegalStateException> { player(random = { ByteArray(it - 1) }).receiveHello(hello) }
    }
}
