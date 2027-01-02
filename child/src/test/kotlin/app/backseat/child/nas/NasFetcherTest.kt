package app.backseat.child.nas

import app.backseat.child.library.InboxTurn
import app.backseat.child.power.StayAwake
import app.backseat.child.power.keepsAwake
import app.backseat.protocol.KEEP_FREE_BYTES
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasWait
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val MB = 1024 * 1024

@OptIn(ExperimentalCoroutinesApi::class)
class NasFetcherTest {
    private val nas = FakeNas().apply {
        files["TV/Krtek/01.mp4"] = film(2 * MB + 5, 1)
        files["TV/Krtek/02.mp4"] = film(3 * MB, 2)
        files["TV/Pat a Mat/Série 1/Díl 2.mp4"] = film(100, 3)
        files["TV/Pat a Mat/Série 1/Díl 10.mp4"] = film(110, 4)
        files["TV/Pat a Mat/cover.jpg"] = film(9)
        files["TV/beside.mp4"] = film(50)
    }
    private val account = NasAccount("nas.local", "video", "me", "right")
    private val store = FakeNasStore(NasMemory(account, "nas-1", "TV"))
    private val movies = FakeMovies()
    private val turn = InboxTurn()
    private val gate = MutableStateFlow<NasWait?>(null)
    private val again = MutableSharedFlow<Unit>()
    private val logged = mutableListOf<String>()

    private fun TestScope.fetcher() = NasFetcher(nas, store, movies, movies, turn, gate, again, StandardTestDispatcher(testScheduler), log = { logged += it })
        .also { backgroundScope.launch { it.run() }; runCurrent() }

    private fun TestScope.pass(seconds: Int = 15) { advanceTimeBy(seconds.seconds); runCurrent() }

    @Test fun showsAreTheFoldersWithEverythingInside() = runTest {
        val shows = fetcher().status.value.shows
        assertEquals(listOf("Krtek", "Pat a Mat"), shows.map { it.name })
        assertEquals(listOf(2, 2), shows.map { it.videos })
        assertEquals(listOf(5L * MB + 5, 210L), shows.map { it.bytes })
        pass()
        assertTrue("nothing wanted, nothing fetched", movies.videos.isEmpty())
    }

    @Test fun aWantedShowIsFetchedWithItsFoldersInOrder() = runTest {
        val fetcher = fetcher()
        fetcher.want("Pat a Mat", true)
        pass()
        assertEquals(listOf("Pat a Mat/Série 1/Díl 2.mp4", "Pat a Mat/Série 1/Díl 10.mp4"), movies.videos.keys.toList())
        assertArrayEquals(film(110, 4), movies.videos["Pat a Mat/Série 1/Díl 10.mp4"])
        val show = fetcher.status.value.shows.last()
        assertEquals(listOf(2, 2, 0L, true), listOf(show.videos, show.have, show.leftBytes, show.wanted))
        assertNull(fetcher.status.value.fetching)
        assertEquals("every session closed", 0, nas.open)
    }

    /** What the remote's two bars show: all of the shows that are wanted, and the video on its way. */
    @Test fun theWholeOnlyGrowsAndTheVideoOnItsWayIsNamed() = runTest {
        val fetcher = fetcher()
        val whole = mutableListOf<Long>()
        val names = linkedSetOf<String?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            fetcher.status.collect { now ->
                val wanted = now.shows.filter { it.wanted }
                if (wanted.size == 2) whole += wanted.sumOf { it.bytes - it.leftBytes } + now.fetchedBytes
                if (now.fetching != null) names += now.file
            }
        }
        fetcher.want("Krtek", true)
        fetcher.want("Pat a Mat", true)
        pass()
        assertEquals(whole.sorted(), whole)
        assertEquals(0L to 5L * MB + 5 + 210, whole.first() to whole.last())
        assertEquals(listOf("01.mp4", "02.mp4", "Díl 2.mp4", "Díl 10.mp4"), names.toList())
    }

    @Test fun aHalfOfAShowNoLongerWantedDoesNotCountForTheOthers() = runTest {
        val fetcher = fetcher()
        nas.onRead = { if (movies.added >= MB) gate.value = NasWait.Busy }
        fetcher.want("Krtek", true)
        fetcher.want("Pat a Mat", true)
        pass()
        assertTrue("the half counts while it waits", fetcher.status.value.fetchedBytes >= MB)
        fetcher.want("Krtek", false)
        runCurrent()
        assertEquals(0L, fetcher.status.value.fetchedBytes)
    }

    @Test fun whatIsOnThePlayerIsNotFetchedWhateverItIsCalled() = runTest {
        movies.videos["Krtek/01.mp4"] = film(2 * MB + 5, 1)
        movies.videos["Other/renamed.mp4"] = film(3 * MB, 2)
        val fetcher = fetcher()
        assertEquals("seen before it is wanted", 1, fetcher.status.value.shows[0].have)
        fetcher.want("Krtek", true)
        pass()
        assertEquals(0L, movies.added)
        assertEquals(2, fetcher.status.value.shows[0].have)
    }

    @Test fun aRemovedVideoStaysAwayUntilItsShowIsWantedAnew() = runTest {
        val fetcher = fetcher()
        fetcher.want("Pat a Mat", true)
        pass()
        movies.videos.remove("Pat a Mat/Série 1/Díl 2.mp4")
        again.emit(Unit)
        pass()
        assertEquals(1, movies.videos.size)
        fetcher.want("Pat a Mat", false)
        fetcher.want("Pat a Mat", true)
        pass()
        assertEquals(2, movies.videos.size)
    }

    @Test fun aShowTickedWhileTheNasIsLookedThroughDoesNotStopTheLook() = runTest {
        lateinit var fetcher: NasFetcher
        var ticked = false
        nas.onList = { path ->
            if (path == "TV/Pat a Mat" && !ticked) {
                ticked = true
                fetcher.want("Pat a Mat", true)
            }
        }
        fetcher = NasFetcher(nas, store, movies, movies, turn, gate, again, StandardTestDispatcher(testScheduler))
        backgroundScope.launch { fetcher.run() }
        pass()
        assertTrue(ticked)
        assertFalse(fetcher.status.value.looking)
        assertEquals(listOf(2, 2), fetcher.status.value.shows.map { it.videos })
        assertEquals("the ticked show is here", 2, movies.videos.size)
    }

    /** Hours the phone is held awake in a day, looking at the NAS every three hours. */
    private suspend fun TestScope.hoursAwakeInADay(fetcher: NasFetcher, sleeping: Boolean = false): Double {
        var since: Long? = null
        var awake = 0L
        val stayAwake = StayAwake(backgroundScope, { testScheduler.currentTime }) { hold ->
            if (hold) since = testScheduler.currentTime else { awake += testScheduler.currentTime - since!!; since = null }
        }
        backgroundScope.launch { fetcher.status.collect { stayAwake.now(busy = false, sleeping = sleeping, atWork = it.keepsAwake) } }
        repeat(8) {
            advanceTimeBy(3.hours)
            stayAwake.touch()
            again.emit(Unit)
        }
        runCurrent()
        stayAwake.close()
        return awake / 3_600_000.0
    }

    @Test fun aNasThatIsOffDoesNotKeepThePhoneAwake() = runTest {
        nas.problem = NasProblem.NotFound
        val fetcher = fetcher()
        fetcher.want("Krtek", true)
        val hours = hoursAwakeInADay(fetcher)
        assertTrue("awake for $hours hours", hours < 5)
        nas.problem = null
        again.emit(Unit)
        pass()
        assertEquals("and it is not given up for good", 2, movies.videos.size)
    }

    @Test fun lookingAtTheNasDoesNotMakeSleepLonger() = runTest {
        gate.value = NasWait.Busy
        val fetcher = fetcher()
        fetcher.want("Krtek", true)
        val hours = hoursAwakeInADay(fetcher, sleeping = true)
        assertTrue("awake for $hours hours", hours < 6)
    }

    @Test fun aNasThatOftenBreaksOffIsNotGivenUpWhileVideosArrive() = runTest {
        repeat(12) { nas.files["TV/Long/%02d.mp4".format(it)] = film(1000 + it, it) }
        val fetcher = fetcher()
        fetcher.want("Long", true)
        var broken = 0
        nas.onRead = { path -> if (path.endsWith("/%02d.mp4".format(broken + 1)) && nas.breaksAfter == Int.MAX_VALUE) { broken++; nas.breaksAfter = 0 } }
        pass(3_600)
        assertEquals(11, broken)
        assertEquals(12, movies.videos.size)
    }

    @Test fun aNewEpisodeComesByItself() = runTest {
        val fetcher = fetcher()
        fetcher.want("Pat a Mat", true)
        pass()
        nas.files["TV/Pat a Mat/Série 2/Díl 1.mp4"] = film(77, 9)
        again.emit(Unit)
        pass()
        assertTrue("Pat a Mat/Série 2/Díl 1.mp4" in movies.videos)
    }

    @Test fun itStopsWhileAVideoPlaysAndGoesOnWhereItWas() = runTest {
        nas.onRead = { if (movies.added >= 1L * MB) gate.value = NasWait.Busy }
        val fetcher = fetcher()
        fetcher.want("Krtek", true)
        pass()
        assertEquals(NasWait.Busy, fetcher.status.value.wait)
        assertTrue(movies.videos.isEmpty())
        val before = movies.added
        advanceTimeBy(1.hours)
        assertEquals(before, movies.added)
        nas.onRead = {}
        gate.value = null
        pass()
        assertEquals(2, movies.videos.size)
        assertEquals("no byte twice", 5L * MB + 5, movies.added)
    }

    @Test fun aBrokenConnectionIsTriedAgain() = runTest {
        nas.breaksAfter = 4
        val fetcher = fetcher()
        fetcher.want("Krtek", true)
        pass()
        assertEquals(NasProblem.Trouble, fetcher.status.value.problem)
        pass(60)
        assertEquals(2, movies.videos.size)
        assertEquals(5L * MB + 5, movies.added)
        assertNull(fetcher.status.value.problem)
    }

    @Test fun theLogSaysWhatTheLibraryFailedOn() = runTest {
        nas.onList = { throw NasException(NasProblem.Trouble, "Trouble null EOFException") }
        fetcher()
        assertEquals(listOf("nas: Trouble null EOFException"), logged)
    }

    @Test fun aRefusedSignInIsNotRepeatedByItself() = runTest {
        nas.password = "changed"
        val fetcher = fetcher()
        assertEquals(NasProblem.Refused, fetcher.status.value.problem)
        advanceTimeBy(2.hours)
        assertEquals(1, nas.connects)
    }

    @Test fun anotherNasGetsNoSignIn() = runTest {
        nas.id = "stranger"
        assertEquals(NasProblem.Another, fetcher().status.value.problem)
    }

    @Test fun aRemoteComesFirst() = runTest {
        nas.onRead = { if (movies.added >= 1L * MB && turn.awaited.value == 0) backgroundScope.launch { turn.lock() }.also { nas.onRead = {} } }
        val fetcher = fetcher()
        fetcher.want("Krtek", true)
        pass()
        assertEquals(NasWait.Remote, fetcher.status.value.wait)
        val before = movies.added
        pass()
        assertEquals(before, movies.added)
        turn.unlock()
        pass()
        assertEquals(2, movies.videos.size)
        assertEquals(5L * MB + 5, movies.added)
    }

    @Test fun oneGigabyteStaysFree() = runTest {
        movies.free = KEEP_FREE_BYTES + 100
        val fetcher = fetcher()
        fetcher.want("Pat a Mat", true)
        movies.free = KEEP_FREE_BYTES + 105 // the second has 110 bytes
        pass()
        assertEquals(1, movies.videos.size)
        assertEquals(5L, fetcher.status.value.missingBytes)
        movies.free += 5
        again.emit(Unit)
        pass()
        assertEquals(2, movies.videos.size)
        assertEquals(0L, fetcher.status.value.missingBytes)
    }

    @Test fun aVideoThatArrivesWrongIsThrownAway() = runTest {
        movies.spoils = true
        val fetcher = fetcher()
        fetcher.want("Pat a Mat", true)
        pass()
        assertTrue(movies.videos.isEmpty() && movies.halves.isEmpty())
        movies.spoils = false
        again.emit(Unit)
        pass()
        assertEquals(2, movies.videos.size)
    }

    @Test fun aVideoChangedMeanwhileIsNotKept() = runTest {
        nas.onRead = { if (movies.added > 0) nas.changed["TV/Krtek/01.mp4"] = 2 }
        val fetcher = fetcher()
        fetcher.want("Krtek", true)
        pass()
        assertEquals(setOf("Krtek/02.mp4"), movies.videos.keys)
    }

    @Test fun unwantedStopsAtOnceAndDeletesNothing() = runTest {
        val fetcher = fetcher()
        fetcher.want("Krtek", true)
        fetcher.want("Pat a Mat", true)
        pass()
        fetcher.want("Krtek", false)
        pass()
        assertEquals(4, movies.videos.size)
        assertFalse(fetcher.status.value.shows[0].wanted)
        assertEquals(setOf("Pat a Mat"), store.memory!!.wanted.keys)
    }

    @Test fun aNewSignInIsKeptOnlyWhenItWorks() = runTest {
        store.memory = null
        val fetcher = fetcher()
        assertThrows(NasException::class.java) { kotlinx.coroutines.runBlocking { NasFetcher(nas, store, movies, movies, turn, gate, again, kotlinx.coroutines.Dispatchers.Unconfined).signIn(account.copy(password = "no")) } }
        assertNull(store.memory)
        fetcher.signIn(account)
        assertEquals(listOf("TV"), fetcher.folders(""))
        fetcher.use("TV")
        runCurrent()
        assertEquals(listOf("Krtek", "Pat a Mat"), fetcher.status.value.shows.map { it.name })
        store.memory = store.memory!!.copy(wanted = mapOf("Krtek" to emptySet()))
        nas.password = "newer"
        fetcher.signIn(account.copy(password = "newer"))
        assertEquals("what was wanted stays", setOf("Krtek"), store.memory!!.wanted.keys)
        fetcher.forget()
        assertNull(store.memory)
        assertNull(fetcher.status.value.address)
    }

    @Test fun pathsStayInsideTheSharedFolder() = runTest {
        val fetcher = fetcher()
        for (bad in listOf("../etc", "TV/..", "/TV", "TV//x", "a\\b")) {
            fetcher.use(bad)
            fetcher.want(bad, true)
        }
        assertEquals("TV", store.memory!!.root)
        assertTrue(store.memory!!.wanted.isEmpty())
    }

    @Test fun theGate() {
        val idle = PlayerState(batteryPercent = 80)
        assertNull(nasGate(idle, listenedTo = false, freeWifi = true))
        assertEquals(NasWait.NoWifi, nasGate(idle, false, freeWifi = false))
        for (busy in listOf(idle.copy(playing = true), idle.copy(sleeping = true), idle.copy(cameraOn = true))) assertEquals(NasWait.Busy, nasGate(busy, false, true))
        assertEquals(NasWait.Busy, nasGate(idle, listenedTo = true, freeWifi = true))
        assertEquals(NasWait.Battery, nasGate(idle.copy(batteryPercent = 50), false, true))
        assertNull(nasGate(idle.copy(batteryPercent = 51), false, true))
        assertNull(nasGate(idle.copy(batteryPercent = 5, charging = true), false, true))
    }

    @Test fun noWifiAsksNothing() = runTest {
        gate.value = NasWait.NoWifi
        val fetcher = fetcher()
        advanceTimeBy(10.minutes)
        assertEquals(0, nas.connects)
        gate.value = null
        again.emit(Unit)
        pass()
        assertEquals(2, fetcher.status.value.shows.size)
    }

    @Test fun aNasThatMovedIsFoundAgainByItsId() = runTest {
        nas.at = mapOf("10.0.0.5" to "stranger", "10.0.0.7" to "nas-1")
        val places = listOf(app.backseat.protocol.NasPlace("Other", "10.0.0.5"), app.backseat.protocol.NasPlace("Home", "10.0.0.7"))
        val fetcher = NasFetcher(nas, store, movies, movies, turn, gate, again, StandardTestDispatcher(testScheduler), find = { places })
        backgroundScope.launch { fetcher.run() }
        runCurrent()
        assertEquals("10.0.0.7", store.memory!!.account.address)
        assertEquals(2, fetcher.status.value.shows.size)
        assertEquals("the password went to the right one only", listOf("10.0.0.7"), nas.signedInAt.distinct())
    }

    @Test fun aFolderJustChosenIsBeingLookedAt() = runTest {
        val fetcher = NasFetcher(nas, store, movies, movies, turn, gate, again, StandardTestDispatcher(testScheduler))
        fetcher.use("Elsewhere")
        assertTrue("before anything ran", fetcher.status.value.looking)
        backgroundScope.launch { fetcher.run() }
        runCurrent()
        assertFalse(fetcher.status.value.looking)
    }

    @Test fun awayFromHomeItSaysSoRatherThanThatThereIsNothing() = runTest {
        gate.value = NasWait.NoWifi
        val fetcher = NasFetcher(nas, store, movies, movies, turn, gate, again, StandardTestDispatcher(testScheduler))
        fetcher.use("TV")
        backgroundScope.launch { fetcher.run() }
        runCurrent()
        assertFalse(fetcher.status.value.looking)
        assertEquals(NasWait.NoWifi, fetcher.status.value.wait)
        fetcher.want("Krtek", true)
        runCurrent()
        assertEquals(NasWait.NoWifi, fetcher.status.value.wait)
    }
}
