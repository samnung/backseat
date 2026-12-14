package app.backseat.child.pairing

import app.backseat.child.core.FakeStore
import app.backseat.protocol.secure.PairingFailure
import app.backseat.protocol.secure.PairingWire
import app.backseat.protocol.secure.RemotePairing
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PairingDeskTest {

    private val registry = RemoteRegistry(FakeStore(), wallClock = { 1_765_000_000_000L })

    // Codes 000000, 000001, 000002, ... in turn: every new code differs from the one before.
    private var draws = 0
    private val counting: (Int) -> ByteArray = { size -> bigEndian(draws++.toLong(), size) }

    private fun TestScope.desk(random: (Int) -> ByteArray = counting) =
        PairingDesk(registry, backgroundScope, clock = { testScheduler.currentTime }, random = random)

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private val PairingDesk.open: PairingMode.Open get() = mode.value as PairingMode.Open

    /** Runs [exchange] to its end against a real remote that knows [code]; returns the remote's last step. */
    private fun pair(exchange: PairingDesk.Exchange, code: String): RemotePairing.Step {
        val remote = RemotePairing(code, NAME)
        var toPlayer = listOf(remote.start())
        var last: RemotePairing.Step? = null
        while (toPlayer.isNotEmpty()) {
            toPlayer = toPlayer.flatMap(exchange::receive).flatMap { message ->
                when (val step = remote.receive(message).also { last = it }) {
                    is RemotePairing.Step.Send -> step.messages
                    is RemotePairing.Step.Paired -> step.messages
                    is RemotePairing.Step.Failed -> step.messages
                }
            }
        }
        return checkNotNull(last)
    }

    /** A wrong attempt: a remote whose code differs from the desk's in the first digit. */
    private fun failOnce(desk: PairingDesk) {
        val step = pair(checkNotNull(desk.begin()), wrong(desk.open.code))
        assertTrue(step is RemotePairing.Step.Failed)
    }

    @Test fun closedRefusesAnExchange() = runTest {
        val desk = desk()
        assertEquals(PairingMode.Closed, desk.mode.value)
        assertNull(desk.begin())
        desk.open()
        desk.close()
        assertEquals(PairingMode.Closed, desk.mode.value)
        assertNull(desk.begin())
    }

    @Test fun openShowsASixDigitCodeAndTheEnd() = runTest {
        advance(1_000)
        val desk = desk()
        desk.open()
        val mode = desk.open
        assertTrue(PairingWire.isCode(mode.code))
        assertEquals(1_000L + 120_000, mode.endsAt)
        assertFalse(mode.lastFailed)
    }

    @Test fun theRightCodeAddsTheRemoteAndCloses() = runTest {
        val desk = desk()
        val added = mutableListOf<PairedRemote>()
        backgroundScope.launch { desk.added.collect { added += it } }
        runCurrent()
        desk.open()
        val exchange = checkNotNull(desk.begin())

        val step = pair(exchange, desk.open.code)
        runCurrent()

        val pairing = (step as RemotePairing.Step.Paired).pairing
        val remote = registry.remotes.value.single()
        assertEquals(pairing.remoteId, remote.id)
        assertEquals(NAME, remote.name)
        assertArrayEquals(pairing.key, remote.key)
        assertEquals(registry.playerId, pairing.playerId)
        assertEquals(listOf(remote.id), added.map { it.id })
        assertEquals(PairingMode.Closed, desk.mode.value)
        assertTrue(exchange.over)
        assertNull(desk.begin())

        // Each exchange gives its remote a new id.
        desk.open()
        assertTrue(pair(checkNotNull(desk.begin()), desk.open.code) is RemotePairing.Step.Paired)
        assertEquals(2, registry.remotes.value.map { it.id }.distinct().size)
    }

    @Test fun aWrongCodeCostsTheCode() = runTest {
        val desk = desk()
        desk.open()
        val before = desk.open
        advance(10_000)

        failOnce(desk)

        val after = desk.open
        assertNotEquals(before.code, after.code)
        assertTrue(after.lastFailed)
        assertEquals(before.endsAt, after.endsAt)
        assertTrue(registry.remotes.value.isEmpty())

        // The old code is spent: trying it is one more wrong attempt.
        assertTrue(pair(checkNotNull(desk.begin()), before.code) is RemotePairing.Step.Failed)
        assertNotEquals(after.code, desk.open.code)
        assertTrue(registry.remotes.value.isEmpty())

        // The code on the screen pairs.
        assertTrue(pair(checkNotNull(desk.begin()), desk.open.code) is RemotePairing.Step.Paired)
        assertEquals(1, registry.remotes.value.size)
        assertEquals(PairingMode.Closed, desk.mode.value)
    }

    @Test fun threeFailuresClose() = runTest {
        val desk = desk()
        desk.open()
        failOnce(desk)
        failOnce(desk)
        assertTrue(desk.mode.value is PairingMode.Open)
        failOnce(desk)
        assertEquals(PairingMode.Closed, desk.mode.value)
        assertNull(desk.begin())
    }

    @Test fun openingAgainRestartsTheCodeTheFailuresAndTheWindow() = runTest {
        val desk = desk()
        desk.open()
        failOnce(desk)
        failOnce(desk)
        val failed = desk.open
        advance(60_000)

        desk.open()

        val reopened = desk.open
        assertNotEquals(failed.code, reopened.code)
        assertFalse(reopened.lastFailed)
        assertEquals(60_000L + 120_000, reopened.endsAt)
        // The count starts again: two more failures leave it open.
        failOnce(desk)
        failOnce(desk)
        assertTrue(desk.mode.value is PairingMode.Open)
        // The first window's end passes; the new one holds until its own end.
        advance(119_999)
        assertTrue(desk.mode.value is PairingMode.Open)
        advance(1)
        assertEquals(PairingMode.Closed, desk.mode.value)
    }

    @Test fun anExchangeThatStopsBeforeAnyRevealCostsNothing() = runTest {
        val desk = desk()
        desk.open()
        val before = desk.open

        val exchange = checkNotNull(desk.begin())
        assertEquals(1, exchange.receive(RemotePairing(before.code, NAME).start()).size)
        exchange.end()
        assertTrue(exchange.over)
        assertEquals(before, desk.mode.value)

        // A broken first message fails the exchange, and costs nothing either.
        val broken = checkNotNull(desk.begin())
        assertArrayEquals(PairingWire.failed(PairingFailure.BadMessage), broken.receive(byteArrayOf(1)).single())
        assertTrue(broken.over)
        assertEquals(before, desk.mode.value)

        // No failure was counted: it still takes three to close.
        failOnce(desk)
        failOnce(desk)
        assertTrue(desk.mode.value is PairingMode.Open)
    }

    @Test fun anExchangeThatStopsAfterARevealCostsTheCode() = runTest {
        val desk = desk()
        desk.open()
        val before = desk.open
        val exchange = checkNotNull(desk.begin())
        val remote = RemotePairing(before.code, NAME)
        val playerKey = exchange.receive(remote.start())
        val commit = (remote.receive(playerKey.single()) as RemotePairing.Step.Send).messages
        assertEquals(1, commit.flatMap(exchange::receive).size) // the player's commitment and nonce

        exchange.end()

        val after = desk.open
        assertNotEquals(before.code, after.code)
        assertTrue(after.lastFailed)
        assertEquals(before.endsAt, after.endsAt)
    }

    @Test fun aSilentExchangeEndsAfterFiveSeconds() = runTest {
        val desk = desk()
        desk.open()
        val before = desk.open
        val exchange = checkNotNull(desk.begin())
        val remote = RemotePairing(before.code, NAME)
        val playerKey = exchange.receive(remote.start())
        advance(3_000)
        // A message 3 s in starts the 5 s again; this one is the player's first reveal.
        (remote.receive(playerKey.single()) as RemotePairing.Step.Send).messages.forEach { exchange.receive(it) }

        advance(4_999)
        assertFalse(exchange.over)
        assertNull(desk.begin())
        advance(1)

        assertTrue(exchange.over)
        // It ended as end() would: after a reveal, that costs the code.
        assertTrue(desk.open.lastFailed)
        assertNotEquals(before.code, desk.open.code)
        assertNotNull(desk.begin())
    }

    @Test fun aSecondExchangeIsRefusedWhileOneRuns() = runTest {
        val desk = desk()
        desk.open()
        val first = checkNotNull(desk.begin())
        assertNull(desk.begin())
        first.receive(RemotePairing(desk.open.code, NAME).start())
        assertNull(desk.begin())
        first.end()
        assertNotNull(desk.begin())
    }

    @Test fun theWindowClosesAfterTwoMinutes() = runTest {
        val desk = desk()
        desk.open()
        advance(119_999)
        assertTrue(desk.mode.value is PairingMode.Open)
        advance(1)
        assertEquals(PairingMode.Closed, desk.mode.value)
        assertNull(desk.begin())
    }

    @Test fun theClockClosesTheWindowEvenIfItsTimerRunsLate() = runTest {
        // A clock of its own, moved without the scheduler: the window's timer never gets to run.
        var now = 0L
        val desk = PairingDesk(registry, backgroundScope, clock = { now }, random = counting)
        desk.open()
        now = 120_000
        assertNull(desk.begin())
        assertEquals(PairingMode.Closed, desk.mode.value)

        desk.open()
        val exchange = checkNotNull(desk.begin())
        val remote = RemotePairing(desk.open.code, NAME)
        val commit = (remote.receive(exchange.receive(remote.start()).single()) as RemotePairing.Step.Send).messages.single()
        now = 240_000
        assertArrayEquals(PairingWire.failed(PairingFailure.Closed), exchange.receive(commit).single())
        assertEquals(PairingMode.Closed, desk.mode.value)
        assertTrue(exchange.over)
    }

    @Test fun closingEndsARunningExchange() = runTest {
        val desk = desk()
        desk.open()
        val exchange = checkNotNull(desk.begin())
        val remote = RemotePairing(desk.open.code, NAME)
        val commit = (remote.receive(exchange.receive(remote.start()).single()) as RemotePairing.Step.Send).messages.single()

        desk.close()

        assertTrue(exchange.over)
        assertArrayEquals(PairingWire.failed(PairingFailure.Closed), exchange.receive(commit).single())
        assertTrue(registry.remotes.value.isEmpty())
    }

    @Test fun theWindowsEndEndsARunningExchange() = runTest {
        // A window shorter than the idle limit, so the window is what ends the exchange.
        val desk = PairingDesk(registry, backgroundScope, clock = { testScheduler.currentTime }, random = counting, window = 3.seconds)
        desk.open()
        val exchange = checkNotNull(desk.begin())
        val remote = RemotePairing(desk.open.code, NAME)
        val commit = (remote.receive(exchange.receive(remote.start()).single()) as RemotePairing.Step.Send).messages.single()

        advance(3_000)

        assertEquals(PairingMode.Closed, desk.mode.value)
        assertTrue(exchange.over)
        assertArrayEquals(PairingWire.failed(PairingFailure.Closed), exchange.receive(commit).single())
    }

    @Test fun aNewCodeEndsARunningExchange() = runTest {
        val desk = desk()
        desk.open()
        val exchange = checkNotNull(desk.begin())
        val remote = RemotePairing(desk.open.code, NAME)
        val commit = (remote.receive(exchange.receive(remote.start()).single()) as RemotePairing.Step.Send).messages.single()
        exchange.receive(commit) // revealed

        desk.open()
        val reopened = desk.open

        assertTrue(exchange.over)
        assertArrayEquals(PairingWire.failed(PairingFailure.Closed), exchange.receive(commit).single())
        // It was over before it stopped: its end costs the new code nothing.
        exchange.end()
        assertEquals(reopened, desk.mode.value)
    }

    @Test fun codesKeepLeadingZeros() = runTest {
        val zeros = desk(random = { ByteArray(it) })
        zeros.open()
        assertEquals("000000", zeros.open.code)

        val real = PairingDesk(registry, backgroundScope, clock = { testScheduler.currentTime })
        repeat(2_000) {
            real.open()
            assertTrue(PairingWire.isCode(real.open.code))
        }
    }

    @Test fun codesAreDrawnAgainPastTheLastWholeMillion() = runTest {
        // Draws at or past 4 294 000 000 are drawn again; a plain modulo would have made the first one 967295.
        val values = ArrayDeque(listOf(0xFFFF_FFFFL, 4_294_000_000L, 4_293_999_999L))
        val desk = desk(random = { size -> bigEndian(values.removeFirst(), size) })
        desk.open()
        assertEquals("999999", desk.open.code)
        assertTrue(values.isEmpty())
    }

    private companion object {
        const val NAME = "iPhone"

        fun wrong(code: String): String = ((code[0] - '0' + 1) % 10).toString() + code.drop(1)

        fun bigEndian(value: Long, size: Int): ByteArray = ByteArray(size) { (value shr (8 * (size - 1 - it))).toByte() }
    }
}
