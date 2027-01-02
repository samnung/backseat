package app.backseat.remote.ble

import app.backseat.protocol.BLE_LINK_VERSION
import app.backseat.protocol.BleInfo
import app.backseat.protocol.Command
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.protocol.PlayerState
import app.backseat.protocol.Reply
import app.backseat.protocol.Request
import app.backseat.protocol.secure.Pairing
import app.backseat.remote.OTHER_PLAYER_ID
import app.backseat.remote.PLAYER_ID
import app.backseat.remote.net.PairOutcome
import app.backseat.remote.pairing.PairingOffer
import app.backseat.remote.pairing.PairingStore
import app.backseat.remote.pairingStore
import app.backseat.remote.pairingWith
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val MINE = "peripheral-mine"
private const val STRANGER = "peripheral-stranger"
private const val SECOND = "peripheral-second"
private const val CODE = "123456"

class BluetoothFinderTest {
    private class Rig(scope: TestScope, stored: Pairing?) {
        val central = FakeBleCentral()
        val pairings: PairingStore = pairingStore(stored)
        val finder = BluetoothFinder(central, pairings, "Test phone")
        val hints = mutableListOf<BluetoothHint?>()
        val offers = mutableListOf<PairingOffer?>()
        val handle: Deferred<BluetoothLinkHandle> =
            scope.backgroundScope.async { finder.open(onHint = { hints += it }, onOffer = { offers += it }) }

        fun player(id: String = MINE) = central.players.getValue(id)

        /** The offer shown now, if any. */
        val offer: PairingOffer? get() = offers.lastOrNull()

        /** Tries [code] with the offer shown, keeping a pairing it makes at once, as the view model does. */
        fun pair(scope: TestScope, code: String = CODE, offer: PairingOffer = this.offer!!): Deferred<PairOutcome> =
            scope.async { offer.pair(code) { pairings.pairing = it } }

        /** No Hello ever went to a player whose id is not the stored pairing's. */
        fun assertNoHelloToAnotherPlayer() {
            for (player in central.players.values) {
                val mine = player.playerId == pairings.pairing?.playerId
                assertTrue(mine || player.hellos.isEmpty(), "a Hello to ${player.id}: ${player.hellos}")
            }
        }

        /** The remote's order, as the player needs it: never a write before the subscription. */
        fun assertSubscribedBeforeWriting() {
            assertTrue(central.players.values.all { it.writesBeforeSubscription == 0 }, "a write before the subscription")
            assertFalse(central.overlapped, "two GATT operations at once")
        }
    }

    /** A rig with [stored] and, in reach, this remote's player: [knows] whether it knows the stored pairing. */
    private fun TestScope.rig(
        stored: Pairing? = pairingWith(PLAYER_ID),
        pairing: Boolean = false,
        knows: Boolean = true,
        inReach: Boolean = true,
    ): Rig {
        val rig = Rig(this, stored)
        val player = FakePlayer(MINE, PLAYER_ID).apply {
            info = BleInfo(pairing = pairing, player = PLAYER_ID)
            if (knows && stored != null) knows(stored)
        }
        rig.central.add(player, inReach)
        return rig
    }

    private fun TestScope.stranger(rig: Rig, pairing: Boolean = false, first: Boolean = true): FakePlayer {
        val other = FakePlayer(STRANGER, OTHER_PLAYER_ID).apply { info = BleInfo(pairing = pairing, player = OTHER_PLAYER_ID) }
        rig.central.players[STRANGER] = other
        rig.central.visible.value = if (first) listOf(STRANGER) + rig.central.visible.value else rig.central.visible.value + STRANGER
        return other
    }

    @Test fun aPairedPlayerGivesALinkWithoutAnyHint() = runTest {
        val r = rig()
        advanceTimeBy(200)
        assertTrue(r.handle.isCompleted)
        assertTrue(r.hints.isEmpty(), "${r.hints}")
        assertTrue(r.offers.isEmpty(), "${r.offers}")
        assertEquals(1, r.player().reads) // the info is still read first: the versions and the id
        assertEquals(listOf("0123456789abcdef"), r.player().hellos)
        r.assertSubscribedBeforeWriting()
        // The link is a session on that connection: states come in, commands go out.
        val link = r.handle.await().link
        val states = Channel<PlayerState>(Channel.UNLIMITED)
        backgroundScope.launch { link.messages.collect { if (it is Reply.State) states.send(it.state) } }
        runCurrent()
        assertEquals(PlayerState(), states.receive()) // the player's first state, at once
        r.player().connection.state(PlayerState(volume = 9))
        assertEquals(9, states.receive().volume)
        link.send(Command.Play)
        runCurrent()
        assertEquals(listOf<Request>(Request.Cmd(Command.Play)), r.player().connection.requests)
        assertEquals(1, r.central.connects.size)
    }

    @Test fun anUnpairedPlayerOffersClosedThenOpenAsItsInfoChanges() = runTest {
        val r = rig(stored = null)
        advanceTimeBy(100)
        assertEquals(1, r.offers.size)
        assertFalse(r.offer!!.open)
        assertTrue(r.hints.isEmpty())
        advanceTimeBy(5_000)
        assertEquals(1, r.offers.size) // the same, as long as nothing changes
        assertTrue(r.player().reads >= 5, "the info is watched every second: ${r.player().reads}")
        r.player().info = BleInfo(pairing = true, player = PLAYER_ID)
        advanceTimeBy(1_100)
        assertEquals(2, r.offers.size)
        assertTrue(r.offer!!.open)
        r.player().info = BleInfo(pairing = false, player = PLAYER_ID)
        advanceTimeBy(1_100)
        assertFalse(r.offer!!.open)
        assertTrue(r.player().hellos.isEmpty())
        assertEquals(1, r.central.connects.size) // all on one connection
        assertFalse(r.handle.isCompleted)
        r.assertSubscribedBeforeWriting()
    }

    @Test fun pairingThroughTheOfferThenTheSameConnectionBecomesTheLink() = runTest {
        val r = rig(stored = null, pairing = true)
        advanceTimeBy(1_025) // an info read is under way: the exchange waits for it, never runs beside it
        val offer = assertNotNull(r.offer)
        assertTrue(offer.open)
        val outcome = r.pair(this, offer = offer)
        advanceTimeBy(2_000)
        val paired = assertIs<PairOutcome.Paired>(outcome.await())
        assertEquals("Test phone", r.player().names[paired.pairing.remoteId])
        assertEquals(PLAYER_ID, paired.pairing.playerId)
        // Then the handshake, on the same connection: nothing left to offer, a link.
        assertTrue(r.handle.isCompleted)
        assertEquals(listOf(offer, null), r.offers)
        assertEquals(1, r.central.connects.size)
        assertEquals(listOf(paired.pairing.remoteId), r.player().hellos)
        assertTrue(r.player().connection.inSession)
        r.assertSubscribedBeforeWriting()
    }

    @Test fun aWrongCodeLeavesTheOfferInPlace() = runTest {
        val r = rig(stored = null, pairing = true)
        advanceTimeBy(100)
        val offer = assertNotNull(r.offer)
        val outcome = r.pair(this, "654321")
        advanceTimeBy(2_000)
        assertEquals(PairOutcome.WrongCode, outcome.await())
        assertSame(offer, r.offer)
        assertEquals(1, r.offers.size)
        assertTrue(r.player().remotes.isEmpty())
        assertTrue(r.player().hellos.isEmpty())
        // The same offer takes the right code next.
        val again = r.pair(this, offer = offer)
        advanceTimeBy(2_000)
        assertIs<PairOutcome.Paired>(again.await())
        assertTrue(r.handle.isCompleted)
        r.assertSubscribedBeforeWriting()
    }

    @Test fun aPairingThePlayerNeverAnswersEndsTheConnectionAndTheNextCodeWorksOnANewOne() = runTest {
        val r = rig(stored = null, pairing = true)
        advanceTimeBy(100)
        r.player().silentToRemoteKeys = 1 // its answers no longer reach this phone, say
        val outcome = r.pair(this)
        advanceTimeBy(4_900)
        assertFalse(outcome.isCompleted)
        advanceTimeBy(200) // the step's 5 s are over
        assertEquals(PairOutcome.Failed, outcome.await())
        assertTrue(r.central.connections.first().disconnected)
        advanceTimeBy(1_000) // the offer goes with the connection
        assertNull(r.offer)
        advanceTimeBy(2_100) // and comes back on a new one
        assertEquals(2, r.central.connects.size)
        assertTrue(r.offer!!.open)
        val again = r.pair(this)
        advanceTimeBy(2_000)
        assertIs<PairOutcome.Paired>(again.await())
        assertTrue(r.handle.isCompleted)
        assertSame(r.central.connections[1], r.player().connection)
        assertTrue(r.player().connection.inSession)
        r.assertSubscribedBeforeWriting()
    }

    @Test fun aFailedThePlayerSentKeepsTheConnection() = runTest {
        val r = rig(stored = null, pairing = true)
        advanceTimeBy(100)
        val offer = assertNotNull(r.offer)
        r.player().info = BleInfo(pairing = false, player = PLAYER_ID)
        val outcome = r.pair(this)
        advanceTimeBy(100)
        assertEquals(PairOutcome.Closed, outcome.await())
        advanceTimeBy(10_000)
        assertFalse(r.central.connection.disconnected)
        assertEquals(1, r.central.connects.size)
        assertSame(offer, r.offers[0])
    }

    @Test fun aPairingWhoseWritesThePlayerRefusesEndsTheConnectionAtOnce() = runTest {
        val r = rig(stored = null, pairing = true)
        advanceTimeBy(100)
        r.player().refusesWrites = true // the player let this phone go, and its system kept the connection
        val outcome = r.pair(this)
        advanceTimeBy(100)
        assertEquals(PairOutcome.Failed, outcome.await())
        assertTrue(r.central.connections.first().disconnected)
        r.player().refusesWrites = false // a new connection is served again
        advanceTimeBy(3_100)
        assertEquals(2, r.central.connects.size)
        val again = r.pair(this)
        advanceTimeBy(2_000)
        assertIs<PairOutcome.Paired>(again.await())
        assertTrue(r.handle.isCompleted)
    }

    @Test fun aPairingRefusedWhileClosedLeavesTheOfferAsItIs() = runTest {
        val r = rig(stored = null, pairing = true)
        advanceTimeBy(100)
        val offer = assertNotNull(r.offer)
        r.player().info = BleInfo(pairing = false, player = PLAYER_ID) // closed before the info says so
        val outcome = r.pair(this)
        advanceTimeBy(500)
        assertEquals(PairOutcome.Closed, outcome.await())
        advanceTimeBy(1_000)
        assertFalse(r.offer!!.open) // and the next read says so
        assertFalse(r.handle.isCompleted)
    }

    @Test fun aPlayerThatSaysNotPairedIsOfferedAndTheStoredPairingIsKeptAndTriedAgain() = runTest {
        val stored = pairingWith(PLAYER_ID)
        val r = rig(stored = stored, knows = false)
        advanceTimeBy(200)
        assertEquals(1, r.player().hellos.size)
        assertFalse(r.offer!!.open) // as unpaired: Pair this phone
        assertSame(stored, r.pairings.pairing) // kept: the answer is not authenticated
        assertFalse(r.handle.isCompleted)
        // Tried again every 10 s, on the same connection, and the offer stays meanwhile.
        advanceTimeBy(9_000)
        assertEquals(1, r.player().hellos.size)
        advanceTimeBy(2_000)
        assertEquals(2, r.player().hellos.size)
        assertEquals(1, r.offers.size)
        assertEquals(1, r.central.connects.size)
        // The player knows it again (a backup came back, say): the next try is a link, with the same pairing.
        r.player().knows(stored)
        advanceTimeBy(11_000)
        assertTrue(r.handle.isCompleted)
        assertEquals(3, r.player().hellos.size)
        assertNull(r.offer)
        assertSame(stored, r.pairings.pairing)
    }

    @Test fun aRefusedPairingIsTriedAtMostFourTimesOnOneConnection() = runTest {
        // The player disconnects a phone on its fifth refusal: the remote's own retries never get it there.
        val r = rig(knows = false, pairing = true)
        advanceTimeBy(200)
        assertEquals(1, r.player().hellos.size) // at 0 s
        for ((at, tries) in listOf(10_500L to 2, 20_500L to 3, 30_500L to 4)) {
            advanceTimeBy(at - currentTime)
            assertEquals(tries, r.player().hellos.size, "at $at ms")
        }
        advanceTimeBy(60_000 - currentTime)
        assertEquals(4, r.player().hellos.size) // not at 40 s nor after, while the connection stays
        assertEquals(1, r.central.connects.size)
        val offer = assertNotNull(r.offer) // unpaired with it: the offer stays, the info still followed
        assertTrue(offer.open)
        val reads = r.player().reads
        advanceTimeBy(3_000)
        assertTrue(r.player().reads >= reads + 2)
        // A code typed now pairs, and the same connection becomes the link.
        val outcome = r.pair(this)
        advanceTimeBy(1_000)
        assertIs<PairOutcome.Paired>(outcome.await())
        assertTrue(r.handle.isCompleted)
        assertEquals(1, r.central.connects.size)
        assertEquals(5, r.player().hellos.size)
    }

    @Test fun aNewConnectionTriesTheRefusedPairingAgain() = runTest {
        val r = rig(knows = false)
        advanceTimeBy(40_000)
        assertEquals(4, r.player().hellos.size)
        r.player().connection.drop()
        advanceTimeBy(3_000) // the read fails within a second, the next connection 2 s later
        assertEquals(2, r.central.connects.size)
        assertEquals(5, r.player().hellos.size)
        assertEquals(1, r.player().connection.hellos.size)
        advanceTimeBy(60_000)
        assertEquals(4, r.player().connection.hellos.size)
    }

    @Test fun aPairingStoredAfterFourRefusalsIsStillTriedOnce() = runTest {
        // One the four tries never used, made over Wi-Fi say: tried once on this connection, at once.
        val r = rig(knows = false)
        advanceTimeBy(40_000)
        assertEquals(4, r.player().hellos.size)
        val made = pairingWith(PLAYER_ID, remote = "fedcba9876543210", key = 5)
        r.player().knows(made)
        r.pairings.pairing = made
        advanceTimeBy(200)
        assertTrue(r.handle.isCompleted)
        assertEquals(listOf("fedcba9876543210"), r.player().hellos.drop(4))
        assertEquals(1, r.central.connects.size)
    }

    @Test fun aNewPairingAfterNotPairedIsTriedAtOnce() = runTest {
        val r = rig(knows = false, pairing = true)
        advanceTimeBy(200)
        val offer = assertNotNull(r.offer)
        assertTrue(offer.open)
        val outcome = r.pair(this)
        advanceTimeBy(1_000) // not after the 10 s of the refused one
        assertIs<PairOutcome.Paired>(outcome.await())
        assertTrue(r.handle.isCompleted)
        assertEquals(2, r.player().hellos.size)
    }

    @Test fun anotherPlayerIsSkippedForMine() = runTest {
        val r = rig()
        stranger(r, first = true)
        advanceTimeBy(300)
        assertEquals(listOf(STRANGER, MINE), r.central.connects) // read, found to be another, left at once
        assertTrue(r.central.connections.first().disconnected)
        assertTrue(r.handle.isCompleted)
        assertTrue(r.offers.all { it == null }, "the other player was offered: ${r.offers}")
        r.assertNoHelloToAnotherPlayer()
        assertEquals(0, r.player(STRANGER).subscribes)
    }

    @Test fun anotherPlayerIsRememberedForAMinute() = runTest {
        val r = rig(inReach = false)
        stranger(r)
        advanceTimeBy(3_000)
        assertEquals(listOf(STRANGER, STRANGER), r.central.connects) // found to be another, then stayed with
        // Its connection drops within the minute: it is still known to be another, so straight back to it.
        r.player(STRANGER).connection.drop()
        advanceTimeBy(5_000)
        assertEquals(3, r.central.connects.size)
        assertNotNull(r.offer)
        // After the minute it is read again first, found to be another again, and stayed with again.
        advanceTimeBy(60_000)
        r.player(STRANGER).connection.drop()
        advanceTimeBy(5_000)
        assertEquals(5, r.central.connects.size)
        assertNotNull(r.offer)
        r.assertNoHelloToAnotherPlayer()
    }

    @Test fun onlyAnotherPlayerInReachIsOffered() = runTest {
        val stored = pairingWith(PLAYER_ID)
        val r = rig(stored = stored, inReach = false)
        stranger(r, pairing = true)
        advanceTimeBy(3_000)
        // Found to be another, left, nothing else seen within a second: back to it, to stay.
        assertEquals(listOf(STRANGER, STRANGER), r.central.connects)
        assertTrue(r.offer!!.open)
        advanceTimeBy(120_000)
        assertEquals(2, r.central.connects.size)
        assertSame(stored, r.pairings.pairing)
        assertTrue(r.player(STRANGER).hellos.isEmpty())
        // A code pairs with it: it is this phone's player from then on.
        val outcome = r.pair(this)
        advanceTimeBy(1_000)
        assertIs<PairOutcome.Paired>(outcome.await())
        assertTrue(r.handle.isCompleted)
        assertEquals(1, r.player(STRANGER).hellos.size)
        r.assertSubscribedBeforeWriting()
    }

    @Test fun myPlayerTurningUpLaterWinsOverTheOneOffered() = runTest {
        val r = rig(inReach = false)
        stranger(r)
        advanceTimeBy(3_000)
        assertNotNull(r.offer)
        r.central.visible.value = r.central.visible.value + MINE
        advanceTimeBy(1_500)
        assertTrue(r.handle.isCompleted)
        assertEquals(MINE, r.central.connects.last())
        assertNull(r.offers.last())
        r.assertNoHelloToAnotherPlayer()
    }

    @Test fun noHelloGoesToAPlayerWithAnotherId() = runTest {
        // Mine is not in reach; the other one is, with pairing mode open, for long enough to be tried again and again.
        val r = rig(inReach = false)
        val other = stranger(r, pairing = true)
        advanceTimeBy(200_000)
        r.assertNoHelloToAnotherPlayer()
        assertTrue(other.connections.size >= 2)
        // The pairing is replaced meanwhile, still one for this remote's own player.
        r.pairings.pairing = pairingWith(PLAYER_ID, key = 9)
        advanceTimeBy(60_000)
        r.assertNoHelloToAnotherPlayer()
        assertFalse(r.handle.isCompleted)
    }

    @Test fun aPlayerWhoseIdChangesGetsNoMoreHellos() = runTest {
        // It refuses the pairing, which would be tried again on the same connection 10 s later.
        val r = rig(knows = false)
        advanceTimeBy(200)
        assertEquals(1, r.player().hellos.size)
        r.player().info = BleInfo(pairing = true, player = OTHER_PLAYER_ID)
        advanceTimeBy(60_000)
        assertEquals(1, r.player().hellos.size)
        assertFalse(r.handle.isCompleted)
    }

    @Test fun aRefusedPairingsRetryQueuedBehindACodeIsNotSent() = runTest {
        // The code is submitted during the info read at which the refused pairing's retry falls due: the
        // exchange goes first, and the retry behind it must not send a Hello with the pairing it replaced.
        val stored = pairingWith(PLAYER_ID)
        val r = rig(stored = stored, knows = false, pairing = true)
        while (r.player().hellos.size < 2) advanceTimeBy(1) // the first retry, at about 10 s
        advanceTimeBy(10_050) // the next one is due now
        val reads = r.player().reads
        while (r.player().reads == reads) advanceTimeBy(1) // the read at which it is taken up is under way
        val before = r.offers.size
        val outcome = r.pair(this)
        advanceTimeBy(1_000)
        val made = assertIs<PairOutcome.Paired>(outcome.await()).pairing
        assertTrue(r.handle.isCompleted)
        assertEquals(listOf(stored.remoteId, stored.remoteId, made.remoteId), r.player().hellos)
        assertEquals(listOf<PairingOffer?>(null), r.offers.drop(before)) // withdrawn once, never offered again
    }

    @Test fun aCodeWaitingForItsTurnOnAConnectionBeingLeftWritesNothing() = runTest {
        val r = rig(inReach = false)
        val other = stranger(r, pairing = true)
        advanceTimeBy(3_000) // stayed with, and offered
        val offer = assertNotNull(r.offer)
        val connection = other.connection
        other.readFails = true
        val reads = other.reads
        while (other.reads == reads) advanceTimeBy(1) // a read is under way, and fails: the finder leaves
        val outcome = r.pair(this, offer = offer)
        advanceTimeBy(1_000)
        assertEquals(PairOutcome.Failed, outcome.await())
        assertTrue(connection.written.isEmpty(), "${connection.written.size} fragments written on a connection being left")
    }

    @Test fun aLinkReturnedAsItsCallerIsCancelledIsClosed() = runTest {
        val stored = pairingWith(PLAYER_ID)
        val central = FakeBleCentral()
        val player = central.add(FakePlayer(MINE, PLAYER_ID))
        val finder = BluetoothFinder(central, pairingStore(stored), "Test phone")
        var offered = false
        lateinit var caller: Job
        caller = backgroundScope.launch {
            finder.open(onHint = {}, onOffer = { offer ->
                if (offer != null) {
                    offered = true
                } else if (offered && player.connection.inSession) {
                    caller.cancel() // the view model stops just as the link is being returned
                }
            })
        }
        advanceTimeBy(1_000)
        assertTrue(offered) // refused first: a retry timer runs in the search
        player.knows(stored)
        advanceTimeBy(11_000)
        assertTrue(caller.isCancelled)
        assertTrue(player.connection.inSession) // the session was made...
        assertTrue(player.connection.disconnected) // ...and closed, not left behind with nobody to read it
    }

    @Test fun aStayIsNotBrokenWhileACodeIsTried() = runTest {
        val r = rig(inReach = false)
        stranger(r, pairing = true)
        advanceTimeBy(3_000)
        val outcome = r.pair(this)
        advanceTimeBy(20) // the exchange is under way
        r.central.visible.value = r.central.visible.value + MINE // this remote's own player turns up meanwhile
        advanceTimeBy(2_000)
        assertIs<PairOutcome.Paired>(outcome.await())
        assertTrue(r.handle.isCompleted)
        assertEquals(listOf(STRANGER, STRANGER), r.central.connects)
    }

    @Test fun aStayIsBrokenOnlyByAPlayerNotReadYet() = runTest {
        // Two other players: both read once, then the first stayed with. When their minute lapses, neither
        // breaks the stay again: only an identifier not read in this search could be this remote's player.
        val r = rig(inReach = false)
        r.central.reportAgainMs = 1_000
        stranger(r)
        val second = FakePlayer(SECOND, "abcdefabcdefabcd").apply { info = BleInfo(pairing = false, player = "abcdefabcdefabcd") }
        r.central.add(second)
        advanceTimeBy(5_000)
        assertEquals(listOf(STRANGER, SECOND, STRANGER), r.central.connects)
        val offers = r.offers.size
        advanceTimeBy(180_000)
        assertEquals(3, r.central.connects.size)
        assertEquals(offers, r.offers.size) // the offer never went
        // One not read yet still does: this remote's own player turning up.
        r.central.visible.value = r.central.visible.value + MINE
        advanceTimeBy(1_500)
        assertTrue(r.handle.isCompleted)
        assertEquals(MINE, r.central.connects.last())
    }

    @Test fun anotherLinkVersionIsAMismatch() = runTest {
        val infos = listOf(
            BleInfo(link = BLE_LINK_VERSION + 1, pairing = true, player = PLAYER_ID),
            BleInfo(protocol = PROTOCOL_VERSION + 1, pairing = true, player = PLAYER_ID),
        )
        for (info in infos) {
            val r = rig()
            r.player().info = info
            advanceTimeBy(20_000)
            assertEquals(listOf<BluetoothHint?>(BluetoothHint.VersionMismatch), r.hints, "$info")
            assertTrue(r.offers.isEmpty())
            assertEquals(0, r.player().subscribes)
            assertTrue(r.player().reads in 4..5, "watched every 5 s: ${r.player().reads}")
            r.handle.cancel()
        }
    }

    @Test fun aStrangersVersionDoesNotKeepThisRemoteFromItsOwnPlayer() = runTest {
        val r = rig()
        stranger(r).info = BleInfo(protocol = PROTOCOL_VERSION + 1, pairing = false, player = OTHER_PLAYER_ID)
        advanceTimeBy(5_000)
        assertTrue(r.handle.isCompleted)
        assertEquals(listOf(STRANGER, MINE), r.central.connects)
        assertTrue(r.hints.isEmpty(), "${r.hints}")
        r.assertNoHelloToAnotherPlayer()
    }

    @Test fun infoThisRemoteCannotReadIsAMismatchToo() = runTest {
        val r = rig()
        r.player().infoBytes = """{"link":2,"something":"else"}""".encodeToByteArray()
        advanceTimeBy(1_000)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.VersionMismatch), r.hints)
        assertEquals(0, r.player().subscribes)
    }

    @Test fun nothingIsShownWhileTheRadioIsOff() = runTest {
        for (radio in listOf(BleRadio.Unknown, BleRadio.Off, BleRadio.Unauthorized, BleRadio.Unsupported)) {
            val r = rig(stored = null, pairing = true)
            r.central.radio.value = radio
            advanceTimeBy(30_000)
            assertEquals(1, r.central.starts)
            assertEquals(0, r.central.scans, "$radio")
            assertTrue(r.hints.isEmpty(), "$radio: ${r.hints}")
            assertTrue(r.offers.isEmpty(), "$radio: ${r.offers}")
            r.central.radio.value = BleRadio.On
            advanceTimeBy(1_000)
            assertEquals(1, r.central.scans)
            assertTrue(r.offer!!.open)
            // Off again: the connection goes, and its offer with it.
            r.central.radio.value = radio
            r.player().connection.drop()
            advanceTimeBy(30_000)
            assertNull(r.offer)
            assertEquals(1, r.central.connects.size)
            r.handle.cancel()
        }
    }

    @Test fun theOfferGoesWhenTheConnectionEnds() = runTest {
        val r = rig(stored = null)
        advanceTimeBy(100)
        assertNotNull(r.offer)
        r.player().connection.drop()
        advanceTimeBy(1_100) // the next read fails
        assertNull(r.offer)
        advanceTimeBy(2_100)
        assertEquals(2, r.central.connects.size)
        assertNotNull(r.offer)
    }

    @Test fun theEndOfAConnectionIsToldEvenWithNoOfferShown() = runTest {
        // Whoever waits for this connection (a view model after a code paired) learns that it is gone.
        val r = rig(knows = true)
        r.player().readFails = true
        advanceTimeBy(100)
        assertEquals(listOf<PairingOffer?>(null), r.offers)
    }

    @Test fun aHandshakeThatFailsEndsTheConnection() = runTest {
        val r = rig()
        r.player().writeHangs = true
        advanceTimeBy(5_100) // no Welcome in time
        assertTrue(r.central.connections.first().disconnected)
        r.player().writeHangs = false
        advanceTimeBy(2_100)
        assertTrue(r.handle.isCompleted)
        assertEquals(2, r.central.connects.size)
    }

    @Test fun nothingInReachScansQuietly() = runTest {
        val r = rig(inReach = false)
        advanceTimeBy(60_000)
        assertEquals(1, r.central.scanning)
        assertTrue(r.central.connects.isEmpty())
        assertTrue(r.hints.isEmpty() && r.offers.isEmpty())
        r.central.visible.value = listOf(MINE)
        advanceTimeBy(100)
        assertEquals(listOf(MINE), r.central.connects)
        assertEquals(0, r.central.scanning) // no scanning while connected to this phone's own player
    }

    @Test fun aConnectionThatFailsIsTriedAgainTwoSecondsLater() = runTest {
        val r = rig()
        r.central.connectFails = true
        advanceTimeBy(1_999)
        assertEquals(1, r.central.connects.size)
        r.central.connectFails = false
        advanceTimeBy(200)
        assertEquals(2, r.central.connects.size)
        assertTrue(r.handle.isCompleted)
    }

    @Test fun aConnectionThatNeverHappensIsGivenUpAfterTenSeconds() = runTest {
        val r = rig()
        r.central.connectHangs = true
        advanceTimeBy(10_100)
        assertEquals(1, r.central.connects.size)
        advanceTimeBy(2_000)
        assertEquals(2, r.central.connects.size)
    }

    @Test fun aSubscriptionThatFailsEndsTheConnection() = runTest {
        val r = rig()
        r.player().subscribeFails = true
        advanceTimeBy(100)
        assertTrue(r.central.connection.disconnected)
        assertTrue(r.player().hellos.isEmpty())
        r.player().subscribeFails = false
        advanceTimeBy(2_100)
        assertTrue(r.handle.isCompleted)
    }

    @Test fun cancellingDisconnects() = runTest {
        val r = rig(stored = null)
        advanceTimeBy(3_000)
        r.handle.cancel()
        runCurrent()
        assertTrue(r.central.connection.disconnected)
    }
}
