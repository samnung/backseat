package app.backseat.remote.ble

import app.backseat.protocol.BLE_LINK_VERSION
import app.backseat.protocol.BleInfo
import app.backseat.protocol.PROTOCOL_VERSION
import app.backseat.remote.FakeHostStore
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val PLAYER = "player-1"

class BluetoothFinderTest {
    private class Rig(scope: TestScope, paired: String? = null) {
        val central = FakeBleCentral()
        val store = FakeHostStore(pairedPlayer = paired)
        val finder = BluetoothFinder(central, store)
        val hints = mutableListOf<BluetoothHint?>()
        val link: Deferred<BluetoothLink> = scope.backgroundScope.async { finder.open { hints += it } }
        val player get() = central.players.getValue(PLAYER)
    }

    private fun TestScope.rig(paired: String? = null, pairing: Boolean = false, inReach: Boolean = true): Rig {
        val rig = Rig(this, paired)
        rig.central.add(FakePlayer(PLAYER).apply { info = BleInfo(pairing = pairing, player = "00112233445566ff") }, inReach)
        return rig
    }

    @Test fun startsTheCentralAndWaitsQuietlyWhileTheRadioIsNotOn() = runTest {
        for (radio in listOf(BleRadio.Unknown, BleRadio.Off, BleRadio.Unauthorized, BleRadio.Unsupported)) {
            val r = Rig(this)
            r.central.radio.value = radio
            r.central.add(FakePlayer(PLAYER).apply { info = BleInfo(pairing = true, player = "00112233445566ff") })
            advanceTimeBy(30_000)
            assertEquals(1, r.central.starts)
            assertEquals(0, r.central.scans, "$radio")
            assertTrue(r.hints.isEmpty(), "$radio: ${r.hints}")
            r.central.radio.value = BleRadio.On
            advanceTimeBy(1_000)
            assertEquals(1, r.central.scans)
            r.link.cancel()
        }
    }

    @Test fun aPlayerThisPhoneNeverPairedWithAndPairingClosedOnlyGetsItsInfoRead() = runTest {
        val r = rig()
        advanceTimeBy(30_000)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.PairThisPhone), r.hints)
        assertEquals(0, r.player.subscribes) // never anything that could bring up a pairing prompt
        assertEquals(0, r.central.connection.written.size)
        assertTrue(r.player.reads >= 25, "the info is watched: ${r.player.reads} reads")
        assertEquals(1, r.central.connects.size) // on one connection
        assertFalse(r.link.isCompleted)
    }

    @Test fun pairingModeOpeningPairsAndTheLinkIsRemembered() = runTest {
        val r = rig()
        advanceTimeBy(5_000)
        r.player.info = BleInfo(pairing = true, player = "00112233445566ff")
        advanceTimeBy(1_100)
        runCurrent()
        assertTrue(r.link.isCompleted)
        assertEquals(PLAYER, r.link.await().peripheral)
        assertEquals(listOf(BluetoothHint.PairThisPhone, BluetoothHint.Pairing, null), r.hints)
        assertEquals(PLAYER, r.store.pairedPlayer)
        assertTrue(r.central.connection.subscribed)
        assertFalse(r.central.connection.disconnected)
    }

    @Test fun aPairedPlayerIsSubscribedAtOnceWithNothingShown() = runTest {
        val r = rig(paired = PLAYER)
        advanceTimeBy(100)
        assertTrue(r.link.isCompleted)
        assertTrue(r.hints.isEmpty(), "${r.hints}")
        assertEquals(1, r.player.reads) // the info is still read first: the versions
    }

    @Test fun pairingShowsPairingWhileThePromptIsUp() = runTest {
        val r = rig(pairing = true)
        r.player.subscribeHangs = true
        advanceTimeBy(30_000)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.Pairing), r.hints)
        assertNull(r.store.pairedPlayer)
        // Nobody answers the prompt: after a minute the attempt is given up and started over.
        advanceTimeBy(31_000)
        assertEquals(listOf(BluetoothHint.Pairing, null), r.hints)
        assertTrue(r.central.connection.disconnected)
    }

    @Test fun anotherVersionIsAMismatchAndIsNeverSubscribedTo() = runTest {
        val infos = listOf(
            BleInfo(protocol = PROTOCOL_VERSION + 1, pairing = true, player = "00112233445566ff"),
            BleInfo(link = BLE_LINK_VERSION + 1, pairing = true, player = "00112233445566ff"),
        )
        for (info in infos) {
            val r = rig(paired = PLAYER)
            r.player.info = info
            advanceTimeBy(20_000)
            assertEquals(listOf<BluetoothHint?>(BluetoothHint.VersionMismatch), r.hints, "$info")
            assertEquals(0, r.player.subscribes)
            assertTrue(r.player.reads in 4..5, "watched every 5 s: ${r.player.reads}")
            r.link.cancel()
        }
    }

    @Test fun infoThisRemoteCannotReadIsAMismatchToo() = runTest {
        val r = rig(paired = PLAYER)
        r.player.infoBytes = """{"link":2,"something":"else"}""".encodeToByteArray()
        advanceTimeBy(1_000)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.VersionMismatch), r.hints)
        assertEquals(0, r.player.subscribes)
    }

    @Test fun refusalsJustAfterPairingAreTriedAgainASecondApart() = runTest {
        val r = rig(pairing = true)
        r.player.subscribeOutcomes += listOf(BleFailure.NotAuthorized, BleFailure.NotAuthorized)
        advanceTimeBy(1_500)
        assertEquals(2, r.player.subscribes)
        assertFalse(r.link.isCompleted)
        advanceTimeBy(1_000)
        assertTrue(r.link.isCompleted)
        assertEquals(PLAYER, r.store.pairedPlayer)
        assertEquals(listOf(BluetoothHint.Pairing, null), r.hints)
    }

    @Test fun refusalsThatGoOnWhilePairingIsOpenStopAfterAFewTries() = runTest {
        val r = rig(pairing = true)
        repeat(20) { r.player.subscribeOutcomes += BleFailure.NotAuthorized }
        advanceTimeBy(6_000)
        assertEquals(5, r.player.subscribes)
        assertEquals(BluetoothHint.PairThisPhone, r.hints.last())
        advanceTimeBy(7_000) // a pause of 10 s from the fifth refusal (at about 4 s) before asking again
        assertEquals(5, r.player.subscribes)
        advanceTimeBy(2_000)
        assertEquals(6, r.player.subscribes)
    }

    @Test fun aPairedPhoneThePlayerForgotIsForgottenHereToo() = runTest {
        val r = rig(paired = PLAYER)
        r.player.subscribeOutcomes += BleFailure.NotAuthorized
        advanceTimeBy(10_000)
        assertNull(r.store.pairedPlayer)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.PairThisPhone), r.hints)
        assertEquals(1, r.player.subscribes) // and nothing more until pairing mode opens
        r.player.info = BleInfo(pairing = true, player = "00112233445566ff")
        advanceTimeBy(1_100)
        assertTrue(r.link.isCompleted)
        assertEquals(PLAYER, r.store.pairedPlayer)
    }

    @Test fun aDeclinedPairingIsNotAskedForAgainStraightAway() = runTest {
        val r = rig(pairing = true)
        r.player.subscribeOutcomes += BleFailure.NotPaired
        advanceTimeBy(100)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.Pairing, BluetoothHint.PairThisPhone), r.hints)
        advanceTimeBy(9_800)
        assertEquals(1, r.player.subscribes)
        advanceTimeBy(300)
        assertEquals(2, r.player.subscribes)
        assertTrue(r.link.isCompleted)
    }

    @Test fun aBondThePlayerRemovedForgetsThePairedPlayer() = runTest {
        val r = rig(paired = PLAYER)
        r.player.subscribeOutcomes += BleFailure.NotPaired
        advanceTimeBy(30_000)
        assertNull(r.store.pairedPlayer)
        assertEquals(1, r.player.subscribes)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.PairThisPhone), r.hints)
    }

    @Test fun thePairedPlayerIsPreferredWhenAnotherIsSeenFirst() = runTest {
        val r = Rig(this, paired = PLAYER)
        r.central.add(FakePlayer("stranger"))
        r.central.add(FakePlayer(PLAYER))
        advanceTimeBy(100)
        assertEquals(listOf(PLAYER), r.central.connects)
        assertTrue(r.link.isCompleted)
    }

    @Test fun anotherPlayerIsUsedWhenThePairedOneIsNotInReach() = runTest {
        val r = Rig(this, paired = "gone")
        r.central.add(FakePlayer(PLAYER))
        advanceTimeBy(999)
        assertTrue(r.central.connects.isEmpty())
        advanceTimeBy(100)
        assertEquals(listOf(PLAYER), r.central.connects)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.PairThisPhone), r.hints)
    }

    @Test fun nothingInReachScansQuietly() = runTest {
        val r = rig(inReach = false)
        advanceTimeBy(60_000)
        assertEquals(1, r.central.scanning)
        assertTrue(r.central.connects.isEmpty())
        assertTrue(r.hints.isEmpty())
        r.central.visible.value = listOf(PLAYER)
        advanceTimeBy(100)
        assertEquals(listOf(PLAYER), r.central.connects)
        assertEquals(0, r.central.scanning) // no scanning while connected
    }

    @Test fun aConnectionThatFailsIsTriedAgainTwoSecondsLater() = runTest {
        val r = rig(paired = PLAYER)
        r.central.connectFailure = BleFailure.Failed
        advanceTimeBy(1_999)
        assertEquals(1, r.central.connects.size)
        r.central.connectFailure = null
        advanceTimeBy(100)
        assertEquals(2, r.central.connects.size)
        assertTrue(r.link.isCompleted)
    }

    @Test fun aConnectionThatNeverHappensIsGivenUpAfterTenSeconds() = runTest {
        val r = rig(paired = PLAYER)
        r.central.connectHangs = true
        advanceTimeBy(10_100)
        assertEquals(1, r.central.connects.size)
        advanceTimeBy(2_000)
        assertEquals(2, r.central.connects.size)
    }

    @Test fun aFailedReadEndsTheConnectionAndTheHint() = runTest {
        val r = rig()
        advanceTimeBy(3_000)
        assertEquals(listOf<BluetoothHint?>(BluetoothHint.PairThisPhone), r.hints)
        r.player.readFailure = BleFailure.Failed
        advanceTimeBy(1_100)
        assertEquals(listOf(BluetoothHint.PairThisPhone, null), r.hints)
        assertTrue(r.central.connections.first().disconnected)
        r.player.readFailure = null
        advanceTimeBy(2_100)
        assertEquals(2, r.central.connects.size)
        assertEquals(listOf(BluetoothHint.PairThisPhone, null, BluetoothHint.PairThisPhone), r.hints)
    }

    @Test fun theRadioGoingOffEndsTheHintAndTheScan() = runTest {
        val r = rig(inReach = false)
        advanceTimeBy(1_000)
        assertEquals(1, r.central.scanning)
        r.central.radio.value = BleRadio.Off
        advanceTimeBy(10_000)
        assertEquals(0, r.central.scanning)
        assertEquals(1, r.central.scans)
        r.central.radio.value = BleRadio.On
        advanceTimeBy(100)
        assertEquals(2, r.central.scans)
    }

    @Test fun aFailedSubscriptionIsNotAPairingProblem() = runTest {
        val r = rig(paired = PLAYER)
        r.player.subscribeOutcomes += BleFailure.Failed
        advanceTimeBy(100)
        assertEquals(PLAYER, r.store.pairedPlayer)
        assertTrue(r.central.connection.disconnected)
        advanceTimeBy(2_100)
        assertTrue(r.link.isCompleted)
        assertTrue(r.hints.isEmpty())
    }

    @Test fun cancellingDisconnects() = runTest {
        val r = rig()
        advanceTimeBy(3_000)
        r.link.cancel()
        runCurrent()
        assertTrue(r.central.connection.disconnected)
    }
}
