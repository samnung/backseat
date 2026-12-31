package app.backseat.protocol.secure

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

class PairingExchangeTest {
    private val code = "000123"
    private val playerId = "00112233445566ff"
    private val remoteId = "a1b2c3d4e5f60718"

    private fun player(code: String = this.code) = PlayerPairing(code, playerId, remoteId)

    /** One message handed from one side to the other. */
    private class Passed(val toPlayer: Boolean, val message: ByteArray) {
        val type: Int get() = message[0].toInt()
        val round: Int get() = message[1].toInt()
    }

    private class Run(val remote: RemotePairing.Step?, val player: PlayerPairing.Step?, val passed: List<Passed>)

    private fun RemotePairing.Step.messages(): List<ByteArray> = when (this) {
        is RemotePairing.Step.Send -> messages
        is RemotePairing.Step.Paired -> messages
        is RemotePairing.Step.Failed -> messages
    }

    private fun PlayerPairing.Step.messages(): List<ByteArray> = when (this) {
        is PlayerPairing.Step.Send -> messages
        is PlayerPairing.Step.Paired -> emptyList()
        is PlayerPairing.Step.Failed -> messages
    }

    /**
     * Passes messages between the two machines until both are finished, or nothing is left to pass.
     * [change] may alter a message on its way. Returns both last steps and what was passed.
     */
    private fun run(
        remote: RemotePairing,
        player: PlayerPairing,
        change: (Passed) -> ByteArray = { it.message },
    ): Run {
        val queue = ArrayDeque(listOf(Passed(toPlayer = true, remote.start())))
        val passed = mutableListOf<Passed>()
        var remoteStep: RemotePairing.Step? = null
        var playerStep: PlayerPairing.Step? = null
        fun finished(step: Any?) = step != null && step !is RemotePairing.Step.Send && step !is PlayerPairing.Step.Send
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            val message = Passed(next.toPlayer, change(next))
            if (message.toPlayer) {
                if (finished(playerStep)) continue
                passed += message
                val step = player.receive(message.message)
                playerStep = step
                step.messages().forEach { queue += Passed(toPlayer = false, it) }
            } else {
                if (finished(remoteStep)) continue
                passed += message
                val step = remote.receive(message.message)
                remoteStep = step
                step.messages().forEach { queue += Passed(toPlayer = true, it) }
            }
        }
        return Run(remoteStep, playerStep, passed)
    }

    @Test
    fun theSameCodePairsBothSides() {
        val p = player()
        val result = run(RemotePairing(code, "iPhone"), p)
        val remoteSide = assertIs<RemotePairing.Step.Paired>(result.remote)
        val playerSide = assertIs<PlayerPairing.Step.Paired>(result.player)
        assertEquals(playerId, remoteSide.pairing.playerId)
        assertEquals(remoteId, remoteSide.pairing.remoteId)
        assertEquals(remoteId, playerSide.remoteId)
        assertEquals("iPhone", playerSide.name)
        assertEquals(32, playerSide.key.size)
        assertContentEquals(playerSide.key, remoteSide.pairing.key)
        assertEquals(2 + 6 * 3 + 2, result.passed.size)
        assertEquals(
            listOf(1, 2) + List(6) { listOf(3, 4, 5) }.flatten() + listOf(6, 7),
            result.passed.map { it.type },
        )
        assertTrue(p.revealed)
    }

    @Test
    fun aWrongDigitFailsAtItsRound() {
        for (position in 0..5) {
            val digit = code[position] - '0'
            val wrong = code.substring(0, position) + ((digit + 1) % 10) + code.substring(position + 1)
            val p = player()
            val result = run(RemotePairing(wrong, "iPhone"), p)

            val remoteSide = assertIs<RemotePairing.Step.Failed>(result.remote, "position $position")
            assertEquals(PairingFailure.NoMatch, remoteSide.reason)
            assertContentEquals(byteArrayOf(8, 1), remoteSide.messages.single())

            // The remote failed on the player's reveal of this round, and revealed nothing for it.
            val lastToRemote = result.passed.last { !it.toPlayer && it.type != 8 }
            assertEquals(4, lastToRemote.type)
            assertEquals(position, lastToRemote.round)
            val reveals = result.passed.filter { it.toPlayer && it.type == 5 }
            assertEquals((0 until position).toList(), reveals.map { it.round })

            assertTrue(p.revealed)
            val playerSide = assertIs<PlayerPairing.Step.Failed>(result.player)
            assertEquals(PairingFailure.NoMatch, playerSide.reason)
            assertTrue(playerSide.messages.isEmpty())
        }
    }

    @Test
    fun aPlayerThatDoesNotKnowTheDigitLearnsNothing() {
        val fake = player(code = "900123")
        val result = run(RemotePairing(code, "iPhone"), fake)
        val remoteSide = assertIs<RemotePairing.Step.Failed>(result.remote)
        assertEquals(PairingFailure.NoMatch, remoteSide.reason)
        assertTrue(result.passed.none { it.type == 5 })
        assertEquals(listOf(1, 2, 3, 4, 8), result.passed.map { it.type })
    }

    /** A remote driven by hand: its key, and the player's key once the player has answered. */
    private class FakeRemote(val keys: P256KeyPair, val playerKey: ByteArray)

    private fun fakeRemoteAgainst(p: PlayerPairing): FakeRemote {
        val keys = SystemCrypto.p256Generate()
        val answer = assertIs<PlayerPairing.Step.Send>(p.receive(byteArrayOf(1) + keys.publicKey))
        val playerKey = answer.messages.single()
        assertEquals(2, playerKey[0].toInt())
        return FakeRemote(keys, playerKey.copyOfRange(1, playerKey.size))
    }

    private fun remoteCommitment(remote: FakeRemote, nonce: ByteArray, round: Int, digit: Int): ByteArray =
        SystemCrypto.hmacSha256(
            nonce,
            byteArrayOf('r'.code.toByte()) + remote.keys.publicKey + remote.playerKey + byteArrayOf(round.toByte(), digit.toByte()),
        )

    @Test
    fun aRemoteThatGuessedWrongIsCaughtByThePlayer() {
        // The same hand-driven remote with the right digit gets through round 0, so the
        // commitment below is built as the player expects.
        val honest = player()
        val known = fakeRemoteAgainst(honest)
        val knownNonce = SystemCrypto.random(32)
        assertIs<PlayerPairing.Step.Send>(honest.receive(byteArrayOf(3, 0) + remoteCommitment(known, knownNonce, 0, 0)))
        val passed = assertIs<PlayerPairing.Step.Send>(honest.receive(byteArrayOf(5, 0) + knownNonce))
        assertTrue(passed.messages.isEmpty())

        val p = player()
        val guesser = fakeRemoteAgainst(p)
        val nonce = SystemCrypto.random(32)
        val commitReveal = assertIs<PlayerPairing.Step.Send>(p.receive(byteArrayOf(3, 0) + remoteCommitment(guesser, nonce, 0, 7)))
        assertEquals(4, commitReveal.messages.single()[0].toInt())
        assertTrue(p.revealed)
        val step = assertIs<PlayerPairing.Step.Failed>(p.receive(byteArrayOf(5, 0) + nonce))
        assertEquals(PairingFailure.NoMatch, step.reason)
        assertContentEquals(byteArrayOf(8, 1), step.messages.single())
        assertTrue(p.revealed)
    }

    @Test
    fun theCodeIsBoundIntoTheKeys() {
        val secret = ByteArray(32) { 1 }
        val transcript = "abc".encodeToByteArray()
        val keys = derivePairingKeys(secret, transcript, "000123")
        assertEquals(160, keys.size)
        assertEquals("1bf51d435ed0fc18803fea92de11c6e3443a95e8ce6b8a98f54b3b8e96a8c273", keys.copyOfRange(0, 32).toHex())
        assertEquals("e76bf61fb0e1c206dcff3c49bcf906336a16f149f23204e84134d19fc10c6d07", keys.copyOfRange(128, 160).toHex())
        val other = derivePairingKeys(secret, transcript, "000124")
        assertEquals("cafdc4afb21ffc2e00c4421db9cdc54ea25f508e0c4c6cd0154461bb637cda86", other.copyOfRange(0, 32).toHex())
    }

    @Test
    fun aKeyThatIsNotOnTheCurveEndsTheExchange() {
        val offCurve = ByteArray(65).also { it[0] = 4 }

        val p = player()
        val playerSide = assertIs<PlayerPairing.Step.Failed>(p.receive(byteArrayOf(1) + offCurve))
        assertEquals(PairingFailure.BadMessage, playerSide.reason)
        assertContentEquals(byteArrayOf(8, 4), playerSide.messages.single())
        assertFalse(p.revealed)

        val r = RemotePairing(code, "iPhone")
        r.start()
        val remoteSide = assertIs<RemotePairing.Step.Failed>(r.receive(byteArrayOf(2) + offCurve))
        assertEquals(PairingFailure.BadMessage, remoteSide.reason)
    }

    private fun flipLastByte(message: ByteArray): ByteArray =
        message.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }

    @Test
    fun aTamperedClosingMessageFails() {
        val toRemote = run(RemotePairing(code, "iPhone"), player()) {
            if (it.type == 6) flipLastByte(it.message) else it.message
        }
        val remoteSide = assertIs<RemotePairing.Step.Failed>(toRemote.remote)
        assertEquals(PairingFailure.BadMessage, remoteSide.reason)
        assertContentEquals(byteArrayOf(8, 4), remoteSide.messages.single())

        val p = player()
        val toPlayer = run(RemotePairing(code, "iPhone"), p) {
            if (it.type == 7) flipLastByte(it.message) else it.message
        }
        val playerSide = assertIs<PlayerPairing.Step.Failed>(toPlayer.player)
        assertEquals(PairingFailure.BadMessage, playerSide.reason)
        assertContentEquals(byteArrayOf(8, 4), playerSide.messages.single())
        assertTrue(p.revealed)
    }

    /** A player that has answered a genuine RemoteKey and waits for the commitment of round 0. */
    private fun playerAfterKeys(): PlayerPairing = player().also { fakeRemoteAgainst(it) }

    /** A remote that has had a genuine PlayerKey and waits for the player's reveal of round 0. */
    private fun remoteAfterKeys(): RemotePairing {
        val r = RemotePairing(code, "iPhone")
        val playerKey = assertIs<PlayerPairing.Step.Send>(player().receive(r.start())).messages.single()
        assertIs<RemotePairing.Step.Send>(r.receive(playerKey))
        return r
    }

    @Test
    fun messagesOutOfOrderAreBad() {
        val toPlayer = listOf(
            "a reveal before the commitment" to byteArrayOf(5, 0) + ByteArray(32),
            "a commitment for round 1" to byteArrayOf(3, 1) + ByteArray(32),
            "a commitment of 31 bytes" to byteArrayOf(3, 0) + ByteArray(31),
            "a commitment of 33 bytes" to byteArrayOf(3, 0) + ByteArray(33),
            "an unknown type" to byteArrayOf(9, 0) + ByteArray(32),
            "a second RemoteKey" to byteArrayOf(1) + SystemCrypto.p256Generate().publicKey,
            "an empty message" to ByteArray(0),
        )
        for ((what, message) in toPlayer) {
            val p = playerAfterKeys()
            val step = assertIs<PlayerPairing.Step.Failed>(p.receive(message), what)
            assertEquals(PairingFailure.BadMessage, step.reason, what)
            assertContentEquals(byteArrayOf(8, 4), step.messages.single(), what)
            assertFalse(p.revealed, what)
            // Once failed, it stays failed and has nothing more to say.
            val after = assertIs<PlayerPairing.Step.Failed>(p.receive(message), what)
            assertEquals(PairingFailure.BadMessage, after.reason)
            assertTrue(after.messages.isEmpty())
        }

        val toRemote = listOf(
            "a reveal for round 1" to byteArrayOf(4, 1) + ByteArray(64),
            "a reveal one byte short" to byteArrayOf(4, 0) + ByteArray(63),
            "a closing message too early" to byteArrayOf(6) + ByteArray(48),
            "an unknown type" to byteArrayOf(9, 0) + ByteArray(64),
            "an empty message" to ByteArray(0),
        )
        for ((what, message) in toRemote) {
            val r = remoteAfterKeys()
            val step = assertIs<RemotePairing.Step.Failed>(r.receive(message), what)
            assertEquals(PairingFailure.BadMessage, step.reason, what)
            assertContentEquals(byteArrayOf(8, 4), step.messages.single(), what)
            val after = assertIs<RemotePairing.Step.Failed>(r.receive(message), what)
            assertTrue(after.messages.isEmpty())
        }
    }

    @Test
    fun theOtherSidesFailureIsPassedOn() {
        val p = playerAfterKeys()
        val busy = assertIs<PlayerPairing.Step.Failed>(p.receive(PairingWire.failed(PairingFailure.Busy)))
        assertEquals(PairingFailure.Busy, busy.reason)
        assertTrue(busy.messages.isEmpty())

        val r = remoteAfterKeys()
        val unknown = assertIs<RemotePairing.Step.Failed>(r.receive(byteArrayOf(8, 77)))
        assertEquals(PairingFailure.BadMessage, unknown.reason)
        assertTrue(unknown.messages.isEmpty())
    }

    @Test
    fun aNameOfTheWrongSizeIsRefused() {
        assertFailsWith<IllegalArgumentException> { RemotePairing(code, "") }
        assertFailsWith<IllegalArgumentException> { RemotePairing(code, "x".repeat(65)) }
        // 32 characters of two bytes each: the limit is in bytes, not characters.
        assertFailsWith<IllegalArgumentException> { RemotePairing(code, "é".repeat(33)) }
        val name = "é".repeat(32)
        val result = run(RemotePairing(code, name), player())
        assertIs<RemotePairing.Step.Paired>(result.remote)
        assertEquals(name, assertIs<PlayerPairing.Step.Paired>(result.player).name)
    }

    @Test
    fun constructorsRefuseWhatIsNotACodeOrAnId() {
        assertFailsWith<IllegalArgumentException> { RemotePairing("12345", "iPhone") }
        assertFailsWith<IllegalArgumentException> { PlayerPairing("12a456", playerId, remoteId) }
        assertFailsWith<IllegalArgumentException> { PlayerPairing(code, "A1B2C3D4E5F60718", remoteId) }
        assertFailsWith<IllegalArgumentException> { PlayerPairing(code, playerId, "a1b2") }
    }

    @Test
    fun codesAndIds() {
        assertTrue(PairingWire.isCode("000123"))
        assertFalse(PairingWire.isCode("12345"))
        assertFalse(PairingWire.isCode("1234567"))
        assertFalse(PairingWire.isCode("12a456"))
        assertFalse(PairingWire.isCode("١٢٣٤٥٦"))

        val id = PairingWire.newId()
        assertEquals(16, id.length)
        assertTrue(id.all { it in '0'..'9' || it in 'a'..'f' }, id)
        assertTrue(PairingWire.isId(id))
        assertFalse(PairingWire.isId("A1B2C3D4E5F60718"))
        assertEquals("00ff10ab7f80c3e2", PairingWire.newId { hex("00ff10ab7f80c3e2") })
        assertFailsWith<IllegalStateException> { PairingWire.newId { ByteArray(7) } }

        assertContentEquals(byteArrayOf(8, 3), PairingWire.failed(PairingFailure.Busy))
        assertTrue(PairingWire.isPairing(byteArrayOf(1)))
        assertTrue(PairingWire.isPairing(byteArrayOf(8, 1)))
        assertFalse(PairingWire.isPairing(byteArrayOf(0x10)))
        assertFalse(PairingWire.isPairing(ByteArray(0)))
    }

    @Test
    fun aShortAnswerFromTheRandomSourceIsRefused() {
        val r = RemotePairing(code, "iPhone", random = { ByteArray(31) })
        val playerKey = assertIs<PlayerPairing.Step.Send>(player().receive(r.start())).messages.single()
        assertFailsWith<IllegalStateException> { r.receive(playerKey) }
        // Nothing went out, and nothing goes on from there.
        val after = assertIs<RemotePairing.Step.Failed>(r.receive(byteArrayOf(4, 0) + ByteArray(64)))
        assertTrue(after.messages.isEmpty())

        val p = PlayerPairing(code, playerId, remoteId, random = { ByteArray(33) })
        val keys = SystemCrypto.p256Generate()
        assertIs<PlayerPairing.Step.Send>(p.receive(byteArrayOf(1) + keys.publicKey))
        assertFailsWith<IllegalStateException> { p.receive(byteArrayOf(3, 0) + ByteArray(32)) }
        assertFalse(p.revealed)
        assertTrue(assertIs<PlayerPairing.Step.Failed>(p.receive(byteArrayOf(3, 0) + ByteArray(32))).messages.isEmpty())
    }

    @Test
    fun startIsCalledOnce() {
        val r = RemotePairing(code, "iPhone")
        val first = assertNotNull(r.start())
        assertEquals(66, first.size)
        assertFailsWith<IllegalStateException> { r.start() }
    }

    /**
     * A real pair driven by hand. [passUntil] hands the queued messages over in order and stops before
     * the first one [stop] picks, leaving it queued; [passed] is what was handed over.
     */
    private inner class Driven {
        val remoteKeys = SystemCrypto.p256Generate()
        val playerKeys = SystemCrypto.p256Generate()
        val remote = RemotePairing(code, "iPhone", keyPair = remoteKeys)
        val player = PlayerPairing(code, playerId, remoteId, keyPair = playerKeys)
        val passed = mutableListOf<Passed>()
        private val queue = ArrayDeque(listOf(Passed(toPlayer = true, remote.start())))

        fun passUntil(stop: (Passed) -> Boolean): Driven {
            while (true) {
                val next = queue.removeFirstOrNull() ?: fail("the exchange ended before the point asked for")
                if (stop(next)) {
                    queue.addFirst(next)
                    return this
                }
                passed += next
                val answers = if (next.toPlayer) {
                    assertIs<PlayerPairing.Step.Send>(player.receive(next.message)).messages
                } else {
                    assertIs<RemotePairing.Step.Send>(remote.receive(next.message)).messages
                }
                answers.forEach { queue += Passed(toPlayer = !next.toPlayer, it) }
            }
        }

        /** The message of [type] for [round] that was handed over. */
        fun passedOf(type: Int, round: Int): ByteArray = passed.single { it.type == type && it.round == round }.message
    }

    private fun assertBadAndNothingElse(step: PlayerPairing.Step, what: String) {
        val failed = assertIs<PlayerPairing.Step.Failed>(step, what)
        assertEquals(PairingFailure.BadMessage, failed.reason, what)
        assertContentEquals(byteArrayOf(8, 4), failed.messages.single(), what)
    }

    @Test
    fun aReplayedOrMisplacedRemoteMessageEndsThePlayersExchange() {
        val waitingForReveal = { it: Passed -> it.toPlayer && it.type == 5 && it.round == 2 }
        val waitingForCommit = { it: Passed -> it.toPlayer && it.type == 3 && it.round == 2 }

        // The player answers one commitment per round: a second one gets no second reveal.
        Driven().passUntil(waitingForReveal).let {
            assertBadAndNothingElse(it.player.receive(it.passedOf(3, 2)), "a second commitment for round 2")
            assertTrue(it.player.revealed)
        }
        Driven().passUntil(waitingForReveal).let {
            assertBadAndNothingElse(it.player.receive(it.passedOf(5, 1)), "the reveal of round 1 again")
            assertTrue(it.player.revealed)
        }
        Driven().passUntil(waitingForCommit).let {
            assertBadAndNothingElse(it.player.receive(it.passedOf(3, 1)), "the commitment of round 1 again")
            assertTrue(it.player.revealed)
        }
        Driven().passUntil(waitingForCommit).let {
            assertBadAndNothingElse(it.player.receive(byteArrayOf(3, 3) + ByteArray(32)), "a commitment for round 3")
            assertTrue(it.player.revealed)
        }
    }

    @Test
    fun aReplayedPlayerRevealGetsNoRemoteReveal() {
        val d = Driven().passUntil { !it.toPlayer && it.type == 4 && it.round == 2 }
        val step = assertIs<RemotePairing.Step.Failed>(d.remote.receive(d.passedOf(4, 1)))
        assertEquals(PairingFailure.BadMessage, step.reason)
        assertContentEquals(byteArrayOf(8, 4), step.messages.single())
    }

    /** What the player makes of a RemoteClosing sealed as a genuine remote would, around [name]. */
    private fun closingWithName(name: ByteArray): PlayerPairing.Step {
        val d = Driven().passUntil { it.type == 6 }
        val transcript = d.passed.filter { it.type in 1..5 }.fold(ByteArray(0)) { all, it -> all + it.message }
        val secret = assertNotNull(SystemCrypto.p256SharedSecret(d.remoteKeys, d.playerKeys.publicKey))
        val keys = derivePairingKeys(secret, transcript, code)
        val sealer = Sealer(SealKeys(keys.copyOfRange(96, 128), keys.copyOfRange(128, 160)))
        return d.player.receive(byteArrayOf(7) + sealer.seal(name))
    }

    @Test
    fun theReceivedNameIsChecked() {
        assertBadAndNothingElse(closingWithName(ByteArray(0)), "an empty name")
        assertBadAndNothingElse(closingWithName(ByteArray(65) { 'x'.code.toByte() }), "a name of 65 bytes")
        assertBadAndNothingElse(closingWithName(hex("c3 28")), "a name that is not UTF-8")
        val name = "é".repeat(32)
        val paired = assertIs<PlayerPairing.Step.Paired>(closingWithName(name.encodeToByteArray()))
        assertEquals(name, paired.name)
    }
}
