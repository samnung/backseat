package app.backseat.remote.videos

import app.backseat.protocol.FILE_PIECE_BYTES
import app.backseat.protocol.PlayerState
import app.backseat.remote.FakeConnector
import app.backseat.remote.WifiTarget
import app.backseat.remote.pairingWith
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VideoSyncTest {
    private val target = WifiTarget("192.168.1.20", pairingWith())
    private val open = SyncGate.Open(target, 1)
    private val busy = SyncGate.Closed(SyncWait.Busy)
    private val small = film(1, size = 1_000)
    private val large = film(2, size = FILE_PIECE_BYTES * 3 + 5)

    private inner class Harness(private val scope: TestScope, wanted: Boolean? = true) {
        private val work = StandardTestDispatcher(scope.testScheduler)
        val f = PhoneFixture(work)
        val player = FakePlayerFiles(Triple("Cars", "large.mp4", large), Triple("", "small.mp4", small))
        val connector = FakeConnector().also { it.fileLink = player::link }
        val choice = MemoryChoice(wanted)
        val sync = VideoSync(connector, f.phone, choice, work, powered = { true })
        val gate = MutableStateFlow<SyncGate>(open)
        val statuses = mutableListOf<SyncStatus>()
        private var job: Job? = null

        fun run() {
            scope.backgroundScope.launch { sync.status.collect { statuses += it } }
            job = scope.backgroundScope.launch { sync.run(gate) }
            scope.runCurrent()
        }

        fun stop() {
            job?.cancel()
            scope.runCurrent()
        }

        val status get() = sync.status.value
    }

    @Test fun copiesWhatIsMissingSmallestFirst() = runTest {
        val h = Harness(this).apply { run() }
        assertEquals(SyncStatus.Same, h.status)
        assertEquals(setOf("Cars/large.mp4", "small.mp4"), h.f.paths())
        assertContentEquals(large, h.f.read("Cars/large.mp4"))
        assertEquals(listOf("|small.mp4", "Cars|large.mp4"), h.player.asked.map { it.first })
        assertEquals(0, h.player.open)
        val copying = h.statuses.filterIsInstance<SyncStatus.Copying>()
        assertTrue(copying.all { it.of == 2 && it.bytes == (large.size + small.size).toLong() })
    }

    @Test fun whatThisPhoneHasUnderAnotherNameIsNotCopied() = runTest {
        val h = Harness(this)
        h.f.put("Mine/renamed.mp4", large)
        h.run()
        assertEquals(listOf("|small.mp4"), h.player.asked.map { it.first })
        assertEquals(setOf("Mine/renamed.mp4", "small.mp4"), h.f.paths())
    }

    @Test fun theSameVideoTwiceOnThePlayerIsCopiedOnce() = runTest {
        val h = Harness(this)
        h.player.videos += Triple("Copy", "again.mp4", small)
        h.run()
        assertEquals(2, h.f.paths().size)
        assertEquals(SyncStatus.Same, h.status)
    }

    @Test fun nothingOfThisPhonesOwnIsEverRemoved() = runTest {
        val h = Harness(this)
        h.f.put("own.mp4", film(9))
        h.player.videos.clear()
        h.run()
        assertEquals(setOf("own.mp4"), h.f.paths())
        assertEquals(SyncStatus.Same, h.status)
    }

    @Test fun asksTheFirstTime() = runTest {
        val h = Harness(this, wanted = null).apply { run() }
        assertEquals(SyncStatus.Ask(2, (large.size + small.size).toLong()), h.status)
        assertTrue(h.f.paths().isEmpty())
        h.sync.choose(true)
        runCurrent()
        assertEquals(SyncStatus.Same, h.status)
        assertEquals(true, h.choice.wanted)
    }

    @Test fun turnedOffItAsksThePlayerNothing() = runTest {
        val h = Harness(this, wanted = false).apply { run() }
        assertEquals(SyncStatus.Off, h.status)
        assertEquals(0, h.connector.fileOpens)
    }

    @Test fun closingTheGateStopsAndOpeningItGoesOnWhereItWas() = runTest {
        val h = Harness(this)
        h.player.hangsAfter = 2
        h.run()
        assertIs<SyncStatus.Copying>(h.status)
        h.gate.value = busy
        runCurrent()
        assertEquals(SyncStatus.Waiting(SyncWait.Busy), h.status)
        assertEquals(0, h.player.open)
        h.player.hangsAfter = null
        h.gate.value = open
        runCurrent()
        assertEquals(SyncStatus.Same, h.status)
        assertEquals("Cars|large.mp4" to 2L * FILE_PIECE_BYTES, h.player.asked.last())
        assertContentEquals(large, h.f.read("Cars/large.mp4"))
    }

    @Test fun aBrokenConnectionIsTriedAgainAndGoesOn() = runTest {
        val h = Harness(this)
        h.player.breaksAfter = 1
        h.run()
        assertEquals(SyncStatus.Trouble, h.status)
        repeat(4) {
            advanceTimeBy(5_000)
            runCurrent()
        }
        assertEquals(SyncStatus.Same, h.status)
        assertEquals(listOf(0L, 1L, 2L, 3L).map { it * FILE_PIECE_BYTES }, h.player.asked.filter { it.first.startsWith("Cars") }.map { it.second })
        assertContentEquals(large, h.f.read("Cars/large.mp4"))
    }

    @Test fun aSpoiledCopyIsMadeAgainOnce() = runTest {
        val h = Harness(this)
        h.player.spoiled["Cars|large.mp4"] = 1
        h.run()
        assertEquals(SyncStatus.Same, h.status)
        assertContentEquals(large, h.f.read("Cars/large.mp4"))
    }

    @Test fun aVideoThatNeverComesRightIsLeftAloneAndTheOthersCome() = runTest {
        val h = Harness(this)
        h.player.spoiled["|small.mp4"] = 99
        h.run()
        assertEquals(SyncStatus.Trouble, h.status)
        assertEquals(setOf("Cars/large.mp4"), h.f.paths())
        val asked = h.player.asked.size
        advanceTimeBy(600_000)
        runCurrent()
        assertEquals(asked, h.player.asked.size)
    }

    @Test fun keepsRoomOnThisPhone() = runTest {
        val h = Harness(this)
        h.f.free = VideoSync.KEEP_FREE_BYTES + small.size
        h.run()
        assertEquals(setOf("small.mp4"), h.f.paths())
        assertEquals(SyncStatus.NoRoom((large.size - small.size).toLong()), h.status)
        h.f.free = 100_000_000_000
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(SyncStatus.Same, h.status)
    }

    @Test fun aNewLibraryOnThePlayerIsLookedAt() = runTest {
        val h = Harness(this).apply { run() }
        val lists = h.player.lists
        h.player.videos += Triple("", "new.mp4", film(5))
        h.gate.value = open.copy(revision = 2)
        runCurrent()
        assertTrue(h.player.lists > lists)
        assertTrue("new.mp4" in h.f.paths())
    }

    @Test fun aNameThatWouldLeaveTheFolderIsNotTaken() = runTest {
        val h = Harness(this)
        h.player.videos.clear()
        h.player.videos += Triple("../..", "evil.mp4", film(5))
        h.player.videos += Triple("", "../evil.mp4", film(6))
        h.run()
        assertTrue(h.f.paths().isEmpty())
        assertTrue(h.player.asked.isEmpty())
    }

    @Test fun stoppedItLeavesNothingOpen() = runTest {
        val h = Harness(this)
        h.player.hangsAfter = 1
        h.sync.copyNow()
        h.run()
        h.stop()
        assertEquals(0, h.player.open)
        assertEquals(false, h.sync.now.value)
        assertEquals(SyncStatus.Waiting(SyncWait.NoWifi), h.status)
    }

    @Test fun theGateIsOpenOnlyWhenNothingElseNeedsThePlayer() {
        val idle = PlayerState(filesAvailable = true, libraryRevision = 4, batteryPercent = 80)
        fun gate(p: PlayerState? = idle, w: WifiTarget? = target, listening: Boolean = false, hotspot: Boolean = false, powered: Boolean = true) =
            syncGate(p, w, listening, hotspot, powered)
        fun closed(why: SyncWait) = SyncGate.Closed(why)
        assertEquals(SyncGate.Open(target, 4), gate())
        assertEquals(closed(SyncWait.NoWifi), gate(p = null))
        assertEquals(closed(SyncWait.NoWifi), gate(w = null))
        assertEquals(closed(SyncWait.OldPlayer), gate(PlayerState()))
        for (p in listOf(idle.copy(playing = true), idle.copy(sleeping = true), idle.copy(cameraOn = true))) assertEquals(closed(SyncWait.Busy), gate(p))
        assertEquals(closed(SyncWait.Busy), gate(listening = true))
        assertEquals(closed(SyncWait.PlayerBattery), gate(idle.copy(batteryPercent = 20)))
        assertEquals(SyncGate.Open(target, 4), gate(idle.copy(batteryPercent = 20, charging = true)))
        assertEquals(SyncGate.Open(target, 4), gate(idle.copy(batteryPercent = null)))
        assertEquals(closed(SyncWait.PhoneBattery), gate(powered = false))
        for (host in listOf("172.20.10.5", "fe80::1%bridge100")) {
            val hot = target.copy(host = host)
            assertEquals(closed(SyncWait.Hotspot), gate(w = hot))
            assertEquals(SyncGate.Open(hot, 4), gate(w = hot, hotspot = true))
        }
    }
}
