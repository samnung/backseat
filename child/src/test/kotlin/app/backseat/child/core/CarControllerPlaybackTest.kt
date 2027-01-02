package app.backseat.child.core

import app.backseat.protocol.BRIGHTNESS_MAX
import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CarControllerPlaybackTest {

    private val engine = FakeEngine()
    private val store = FakeStore()

    /** Everything the controller reported through `onError`. */
    private val errors = mutableListOf<Throwable>()

    /** A controller on [scope] (the test's background scope by default) with its library loaded. */
    private suspend fun TestScope.controller(
        source: FakeSource = FakeSource(),
        device: FakeDevice = FakeDevice(volume = 5, volumeMax = 15),
        scope: CoroutineScope = backgroundScope,
        refresh: Boolean = true,
    ): CarController {
        val controller = CarController(engine, device, store, source, FakeCamera(), scope, onError = { errors += it })
        if (refresh) controller.refreshLibrary()
        runCurrent()
        return controller
    }

    private fun TestScope.send(controller: CarController, vararg commands: Command) {
        commands.forEach { controller.handle(it) }
        runCurrent()
    }

    private fun TestScope.emit(event: EngineEvent) {
        engine.emit(event)
        runCurrent()
    }

    /** The engine reports that the video it holds played to its end. */
    private fun TestScope.ended() {
        engine.emitEnded()
        runCurrent()
    }

    /** The engine reports that the video it holds cannot be played. */
    private fun TestScope.failed() {
        engine.emitError()
        runCurrent()
    }

    /** Plays [id] from 0 and returns the controller. */
    private suspend fun TestScope.playing(id: String, source: FakeSource = FakeSource()): CarController {
        val controller = controller(source)
        send(controller, Command.PlayVideo(id))
        return controller
    }

    private fun CarController.playable(id: String): Boolean =
        library().sections.flatMap { it.videos }.single { it.id == id }.playable

    /** The videos the library shows greyed out. */
    private fun CarController.unplayable(): Set<String> =
        library().sections.flatMap { it.videos }.filterNot { it.playable }.map { it.id }.toSet()

    /** Plays [id] and lets the engine fail on it, so it is marked; playback moves on from there. */
    private fun TestScope.broken(controller: CarController, id: String) {
        send(controller, Command.PlayVideo(id))
        failed()
        assertFalse(controller.playable(id))
    }

    /** The engine reports that the video it holds is really playing (frames moving). */
    private fun TestScope.started() {
        engine.emitStarted()
        runCurrent()
    }

    // --- PlayVideo ---

    @Test fun playVideoLoadsAtSavedPosition() = runTest {
        store.setPosition("a", 20_000)
        val controller = controller()
        send(controller, Command.PlayVideo("a"))
        assertEquals("a-uri" to 20_000L, engine.loaded)
        assertTrue(engine.playing)
        val state = controller.state.value
        assertTrue(state.playing)
        assertEquals("a", state.videoId)
        assertEquals("a", state.title)
        assertEquals(20_000L, state.positionMs)
        assertEquals(60_000L, state.durationMs)
        assertEquals("a", store.lastVideoId)
    }

    @Test fun playVideoNearEndStartsFromZero() = runTest {
        store.setPosition("a", 55_000)
        val controller = controller()
        send(controller, Command.PlayVideo("a"))
        assertEquals("a-uri" to 0L, engine.loaded)
        assertEquals(0L, controller.state.value.positionMs)
    }

    @Test fun playVideoSavesThePositionOfTheVideoBeingLeft() = runTest {
        val controller = playing("a")
        engine.positionMs = 33_000
        send(controller, Command.PlayVideo("b"))
        assertEquals(33_000L, store.position("a"))
        assertEquals("b-uri" to 0L, engine.loaded)
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b", store.lastVideoId)
    }

    @Test fun playVideoUnknownOrUnplayableIsIgnored() = runTest {
        val source = FakeSource(listOf(video("a"), video("b"), video("c", playable = false), video("d").copy(uri = "")))
        val controller = controller(source)
        broken(controller, "b") // nothing playable after it: back on the library
        assertNull(controller.state.value.videoId)
        send(controller, Command.PlayVideo("x"), Command.PlayVideo("b"), Command.PlayVideo("c"), Command.PlayVideo("d"))
        assertEquals(1, engine.loadCount)
        assertNull(controller.state.value.videoId)
        assertEquals("b", store.lastVideoId)
    }

    @Test fun commandsBeforeTheFirstRefreshSeeAnEmptyLibrary() = runTest {
        store.lastVideoId = "a"
        val controller = controller(refresh = false)
        send(controller, Command.PlayVideo("a"), Command.Play, Command.Next)
        assertNull(engine.loaded)
        assertNull(controller.state.value.videoId)
    }

    // --- Play / TogglePlay / Pause ---

    @Test fun playWithNothingLoadedResumesLast() = runTest {
        store.lastVideoId = "b"
        store.setPosition("b", 7_000)
        val controller = controller()
        send(controller, Command.Play)
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b-uri" to 7_000L, engine.loaded)
        assertTrue(controller.state.value.playing)
    }

    @Test fun togglePlayWithNothingLoadedResumesLast() = runTest {
        store.lastVideoId = "c"
        val controller = controller()
        send(controller, Command.TogglePlay)
        assertEquals("c", controller.state.value.videoId)
        assertTrue(controller.state.value.playing)
    }

    @Test fun playWithNoLastVideoDoesNothing() = runTest {
        val controller = controller()
        send(controller, Command.Play, Command.TogglePlay)
        assertNull(controller.state.value.videoId)
        assertNull(engine.loaded)
    }

    @Test fun togglePlayPausesAndResumes() = runTest {
        val controller = playing("a")
        send(controller, Command.TogglePlay)
        assertFalse(engine.playing)
        assertFalse(controller.state.value.playing)
        send(controller, Command.TogglePlay)
        assertTrue(engine.playing)
        assertTrue(controller.state.value.playing)
        assertEquals(1, engine.loadCount)
    }

    @Test fun twoQuickTogglesEndWhereTheyStarted() = runTest {
        val controller = playing("a")
        send(controller, Command.TogglePlay, Command.TogglePlay)
        assertTrue(engine.playing)
        assertTrue(controller.state.value.playing)
    }

    @Test fun playWhenPausedResumesTheSameVideo() = runTest {
        val controller = playing("a")
        send(controller, Command.Pause)
        send(controller, Command.Play)
        assertTrue(controller.state.value.playing)
        assertEquals("a", controller.state.value.videoId)
        assertEquals(1, engine.loadCount)
    }

    @Test fun playingFollowsEngineEvents() = runTest {
        val controller = playing("a")
        emit(EngineEvent.PlayingChanged(false))
        assertFalse(controller.state.value.playing)
        emit(EngineEvent.PlayingChanged(true))
        assertTrue(controller.state.value.playing)
    }

    @Test fun pauseWithNothingLoadedDoesNothing() = runTest {
        val controller = controller()
        send(controller, Command.Pause)
        assertNull(controller.state.value.videoId)
        assertTrue(store.positions().isEmpty())
    }

    @Test fun positionSavedOnPause() = runTest {
        val controller = playing("a")
        engine.positionMs = 12_000
        send(controller, Command.Pause)
        assertEquals(12_000L, store.position("a"))
        assertEquals(12_000L, controller.state.value.positionMs)
        assertFalse(controller.state.value.playing)
    }

    // --- Stop ---

    @Test fun stopSavesPositionAndShowsLibrary() = runTest {
        val controller = playing("a")
        var wakes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.wakeRequests.collect { wakes++ } }
        engine.positionMs = 12_000
        send(controller, Command.Stop)
        assertNull(controller.state.value.videoId)
        assertFalse(controller.state.value.playing)
        assertTrue(engine.stopped)
        assertEquals(12_000L, store.position("a"))
        assertEquals("a", store.lastVideoId)
        assertEquals(0, wakes)
    }

    @Test fun stopWithNothingLoadedDoesNothing() = runTest {
        val controller = controller()
        val before = controller.state.value
        send(controller, Command.Stop)
        assertEquals(before, controller.state.value)
        assertFalse(engine.stopped)
        assertNull(engine.loaded)
        assertTrue(engine.seeks.isEmpty())
        assertTrue(store.positions().isEmpty())
    }

    @Test fun playAfterStopResumesTheSameVideo() = runTest {
        val controller = playing("a")
        engine.positionMs = 12_000
        send(controller, Command.Stop, Command.Play)
        assertEquals("a", controller.state.value.videoId)
        assertEquals("a-uri" to 12_000L, engine.loaded)
        assertTrue(controller.state.value.playing)
    }

    // --- Seeking ---

    @Test fun seekByClamps() = runTest {
        val controller = playing("a")
        engine.positionMs = 5_000
        send(controller, Command.SeekBy(-10_000))
        assertEquals(0L, engine.positionMs)
        assertEquals(0L, controller.state.value.positionMs)
        engine.positionMs = 55_000
        send(controller, Command.SeekBy(10_000))
        assertEquals(60_000L, engine.positionMs)
        assertEquals(60_000L, controller.state.value.positionMs)
    }

    @Test fun seekByMovesRelativeToTheEnginePosition() = runTest {
        val controller = playing("a")
        engine.positionMs = 20_000
        send(controller, Command.SeekBy(10_000))
        assertEquals(listOf(30_000L), engine.seeks)
        assertEquals(30_000L, controller.state.value.positionMs)
    }

    @Test fun seekToClamps() = runTest {
        val controller = playing("a")
        send(controller, Command.SeekTo(-1))
        assertEquals(0L, controller.state.value.positionMs)
        send(controller, Command.SeekTo(90_000))
        assertEquals(60_000L, controller.state.value.positionMs)
        send(controller, Command.SeekTo(42_000))
        assertEquals(listOf(0L, 60_000L, 42_000L), engine.seeks)
    }

    @Test fun seekUsesTheEngineDurationOnceKnown() = runTest {
        val controller = playing("a")
        engine.durationMs = 90_000
        send(controller, Command.SeekTo(80_000))
        assertEquals(80_000L, controller.state.value.positionMs)
        assertEquals(90_000L, controller.state.value.durationMs)
    }

    @Test fun seekWithNothingLoadedDoesNothing() = runTest {
        val controller = controller()
        send(controller, Command.SeekTo(5_000), Command.SeekBy(10_000))
        assertTrue(engine.seeks.isEmpty())
        val untouched = PlayerState(
            volume = 5, volumeMax = 15, nightAvailable = true, libraryRevision = 1,
            filesAvailable = true, takesFiles = true, fetchesFromNas = true, limitsEpisodes = true,
        )
        assertEquals(untouched, controller.state.value)
    }

    // --- Previous / Next ---

    @Test fun previousRestartsAfterThreeSeconds() = runTest {
        val controller = playing("b")
        engine.positionMs = 4_000
        send(controller, Command.Previous)
        assertEquals(listOf(0L), engine.seeks)
        assertEquals("b", controller.state.value.videoId)
        assertEquals(0L, controller.state.value.positionMs)
        engine.positionMs = 2_000
        send(controller, Command.Previous)
        assertEquals("a", controller.state.value.videoId)
        assertEquals("a-uri" to 0L, engine.loaded)
        assertEquals(2_000L, store.position("b"))
    }

    @Test fun previousOnTheFirstVideoSeeksToZero() = runTest {
        val controller = playing("a")
        engine.positionMs = 1_000
        send(controller, Command.Previous)
        assertEquals(listOf(0L), engine.seeks)
        assertEquals("a", controller.state.value.videoId)
        assertEquals(1, engine.loadCount)
    }

    @Test fun previousSkipsUnplayableVideos() = runTest {
        val controller = controller()
        broken(controller, "b")
        assertEquals("c", controller.state.value.videoId)
        send(controller, Command.Previous)
        assertEquals("a", controller.state.value.videoId)
    }

    @Test fun nextLoadsTheNextVideoAndSavesTheOneLeft() = runTest {
        val controller = playing("a")
        engine.positionMs = 15_000
        send(controller, Command.Next)
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b-uri" to 0L, engine.loaded)
        assertEquals(15_000L, store.position("a"))
        assertEquals("b", store.lastVideoId)
    }

    @Test fun nextAtEndOfSectionStops() = runTest {
        val controller = playing("c")
        engine.positionMs = 30_000
        send(controller, Command.Next)
        val state = controller.state.value
        assertNull(state.videoId)
        assertNull(state.title)
        assertEquals(0L, state.positionMs)
        assertEquals(0L, state.durationMs)
        assertFalse(state.playing)
        assertTrue(engine.stopped)
        assertEquals(30_000L, store.position("c"))
    }

    @Test fun nextStaysInTheSection() = runTest {
        val source = FakeSource(listOf(video("a"), video("b", section = "Cartoons"), video("c", section = "Cartoons")))
        val controller = playing("a", source)
        send(controller, Command.Next)
        assertNull(controller.state.value.videoId)
        assertTrue(engine.stopped)
    }

    @Test fun nextFollowsTitleOrderNotScanOrder() = runTest {
        val source = FakeSource(listOf(video("Ep 10"), video("Ep 2"), video("Ep 1")))
        val controller = playing("Ep 1", source)
        send(controller, Command.Next)
        assertEquals("Ep 2", controller.state.value.videoId)
        send(controller, Command.Next)
        assertEquals("Ep 10", controller.state.value.videoId)
    }

    @Test fun unplayableVideoIsSkippedByNext() = runTest {
        val controller = controller()
        broken(controller, "b")
        send(controller, Command.PlayVideo("a"), Command.Next)
        assertEquals("c", controller.state.value.videoId)
    }

    @Test fun nextWithNothingLoadedDoesNothing() = runTest {
        val controller = controller()
        send(controller, Command.Next, Command.Previous)
        assertNull(controller.state.value.videoId)
        assertNull(engine.loaded)
        assertFalse(engine.stopped)
    }

    // --- Engine events ---

    @Test fun endedPlaysNextAndResetsPosition() = runTest {
        val controller = playing("a")
        engine.positionMs = 60_000
        ended()
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b-uri" to 0L, engine.loaded)
        assertEquals(0L, store.position("a"))
    }

    @Test fun endedOnTheLastVideoEndsOnTheLibrary() = runTest {
        val controller = playing("c")
        engine.positionMs = 60_000
        ended()
        assertNull(controller.state.value.videoId)
        assertTrue(engine.stopped)
        assertEquals(0L, store.position("c"))
    }

    @Test fun errorSkipsToNextAndMarksUnplayable() = runTest {
        val controller = playing("a")
        val revision = controller.state.value.libraryRevision
        failed()
        assertEquals("b", controller.state.value.videoId)
        assertEquals(setOf("a"), controller.unplayable())
        assertFalse(controller.playable("a"))
        assertEquals(revision + 1, controller.state.value.libraryRevision)
        assertEquals(revision + 1, controller.library().revision)
    }

    @Test fun aSecondErrorInARowStopsOnTheLibraryAndMarksNothingMore() = runTest {
        // Two failures with nothing played in between: more likely the phone (storage, decoder) than
        // the files, so the rest of the section is not greyed out one by one.
        val controller = playing("a")
        failed()
        assertEquals("b", controller.state.value.videoId)
        failed()
        assertNull(controller.state.value.videoId)
        assertFalse(controller.state.value.playing)
        assertTrue(engine.stopped)
        assertEquals(2, engine.loadCount)
        assertEquals(setOf("a"), controller.unplayable())
        assertEquals(2, controller.state.value.libraryRevision)
        // "b" is not marked: Play tries it again.
        send(controller, Command.Play)
        assertEquals("b", controller.state.value.videoId)
        assertEquals(3, engine.loadCount)
    }

    @Test fun anErrorAfterAVideoReallyPlayedStartsANewChain() = runTest {
        val controller = playing("a")
        failed()
        assertEquals("b", controller.state.value.videoId)
        started() // "b" played for a while
        failed()
        assertEquals("c", controller.state.value.videoId)
        assertEquals(setOf("a", "b"), controller.unplayable())
        failed() // the second in a row since "b" played
        assertNull(controller.state.value.videoId)
        assertEquals(setOf("a", "b"), controller.unplayable())
    }

    @Test fun aChosenVideoStartsANewChain() = runTest {
        val source = FakeSource(listOf(video("a"), video("b"), video("c"), video("d")))
        val controller = playing("a", source)
        failed()
        assertEquals("b", controller.state.value.videoId)
        send(controller, Command.PlayVideo("c")) // chosen, not reached by the error
        failed()
        assertEquals("d", controller.state.value.videoId)
        assertEquals(setOf("a", "c"), controller.unplayable())
    }

    @Test fun aStartedEventForAnotherVideoDoesNotEndTheChain() = runTest {
        val controller = playing("a")
        failed()
        engine.emit(EngineEvent.Started("a-uri")) // late, about the video already replaced
        runCurrent()
        failed()
        assertNull(controller.state.value.videoId)
        assertEquals(setOf("a"), controller.unplayable())
    }

    @Test fun marksLastOnlyAsLongAsTheProcess() = runTest {
        val controller = playing("a")
        failed()
        assertFalse(controller.playable("a"))
        // The app starts again (a new process) with the same saved state.
        val restarted = CarController(FakeEngine(), FakeDevice(), store, FakeSource(), FakeCamera(), backgroundScope)
        restarted.refreshLibrary()
        runCurrent()
        assertTrue(restarted.playable("a"))
        assertTrue(restarted.unplayable().isEmpty())
    }

    @Test fun errorWithNothingLoadedIsIgnored() = runTest {
        val controller = controller()
        emit(EngineEvent.Error("a-uri"))
        emit(EngineEvent.Ended("a-uri"))
        assertTrue(controller.unplayable().isEmpty())
        assertEquals(1, controller.state.value.libraryRevision)
        assertNull(controller.state.value.videoId)
        assertNull(engine.loaded)
        assertFalse(engine.stopped)
    }

    @Test fun errorAfterTheSectionEndedIsIgnored() = runTest {
        val controller = playing("c")
        send(controller, Command.Next)
        emit(EngineEvent.Error("c-uri"))
        assertTrue(controller.unplayable().isEmpty())
        assertEquals(1, controller.state.value.libraryRevision)
    }

    @Test fun staleErrorForReplacedVideoIsIgnored() = runTest {
        val controller = playing("a")
        val revision = controller.state.value.libraryRevision
        send(controller, Command.PlayVideo("b"))
        emit(EngineEvent.Error("a-uri"))
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b-uri" to 0L, engine.loaded)
        assertTrue(controller.unplayable().isEmpty())
        assertEquals(revision, controller.state.value.libraryRevision)
    }

    @Test fun staleErrorQueuedBehindAPlayVideoIsIgnored() = runTest {
        val controller = playing("a")
        // The command is already queued when the engine reports the failure of "a".
        controller.handle(Command.PlayVideo("b"))
        engine.emitError("a-uri")
        runCurrent()
        assertEquals("b", controller.state.value.videoId)
        assertTrue(controller.unplayable().isEmpty())
    }

    @Test fun staleEndedForReplacedVideoIsIgnored() = runTest {
        store.setPosition("b", 20_000)
        val controller = playing("a")
        send(controller, Command.PlayVideo("b"))
        emit(EngineEvent.Ended("a-uri"))
        assertEquals("b", controller.state.value.videoId)
        assertEquals("b-uri" to 20_000L, engine.loaded)
        assertEquals(2, engine.loadCount) // "a", then "b"; nothing skipped on to "c"
        assertEquals(20_000L, store.position("b"))
    }

    // --- Failing calls ---

    @Test fun throwingEngineCallIsReportedAndLaterCommandsStillWork() = runTest {
        val controller = controller()
        engine.failNextPlay = true
        send(controller, Command.PlayVideo("a"))
        assertEquals(1, errors.size)
        assertTrue(errors.single() is IllegalStateException)
        send(controller, Command.VolumeStep(1))
        assertEquals(6, controller.state.value.volume)
        // The video the engine holds is the one the state shows, so its events still apply.
        assertEquals("a", controller.state.value.videoId)
        send(controller, Command.Play)
        assertTrue(controller.state.value.playing)
        failed()
        assertEquals("b", controller.state.value.videoId)
    }

    @Test fun throwingStoreIsReportedAndLaterCommandsStillWork() = runTest {
        val controller = playing("a")
        engine.positionMs = 12_000
        store.failNextSetPosition = true
        send(controller, Command.Pause)
        assertEquals(1, errors.size)
        assertTrue(errors.single() is IOException)
        send(controller, Command.VolumeStep(1))
        assertEquals(6, controller.state.value.volume)
        send(controller, Command.Play, Command.Pause)
        assertEquals(12_000L, store.position("a"))
    }

    @Test fun throwingFinalSaveIsReported() = runTest {
        val job = Job(backgroundScope.coroutineContext[Job])
        val controller = controller(scope = backgroundScope + job)
        send(controller, Command.PlayVideo("a"))
        store.failNextSetPosition = true
        job.cancel()
        runCurrent()
        assertEquals(1, errors.size)
        assertTrue(errors.single() is IOException)
        assertTrue(backgroundScope.coroutineContext[Job]!!.isActive)
        assertEquals("a", controller.state.value.videoId)
    }
    // --- Empty library ---

    @Test fun emptyLibraryIsHarmless() = runTest {
        store.lastVideoId = "x"
        val controller = controller(FakeSource(emptyList()))
        send(
            controller,
            Command.Play, Command.TogglePlay, Command.Pause, Command.Next, Command.Previous,
            Command.SeekBy(10_000), Command.SeekTo(5_000), Command.PlayVideo("x"),
        )
        assertNull(controller.state.value.videoId)
        assertNull(engine.loaded)
        assertTrue(controller.library().sections.isEmpty())
        assertEquals(0, controller.state.value.libraryRevision)
    }

    // --- Volume and brightness ---

    @Test fun volumeStepClamps() = runTest {
        val loud = FakeDevice(volume = 15, volumeMax = 15)
        val controller = controller(device = loud)
        assertEquals(15, controller.state.value.volume)
        assertEquals(15, controller.state.value.volumeMax)
        send(controller, Command.VolumeStep(1))
        assertEquals(15, controller.state.value.volume)
        assertEquals(15, loud.volume)
        send(controller, Command.VolumeStep(-100))
        assertEquals(0, controller.state.value.volume)
        assertEquals(0, loud.volume)
        send(controller, Command.VolumeStep(-1))
        assertEquals(0, controller.state.value.volume)
        assertEquals(0, loud.volume)
    }

    @Test fun volumeStepSetsTheDeviceVolume() = runTest {
        val device = FakeDevice(volume = 5, volumeMax = 15)
        val controller = controller(device = device)
        send(controller, Command.VolumeStep(1), Command.VolumeStep(1), Command.VolumeStep(1))
        assertEquals(8, device.volume)
        assertEquals(8, controller.state.value.volume)
    }

    @Test fun outsideVolumeChangeShowsInState() = runTest {
        val device = FakeDevice(volume = 5, volumeMax = 15)
        val controller = controller(device = device)
        device.emitVolume(9)
        runCurrent()
        assertEquals(9, controller.state.value.volume)
        send(controller, Command.VolumeStep(1))
        assertEquals(10, device.volume)
    }

    @Test fun brightnessIsRememberedAcrossRestarts() = runTest {
        val controller = controller()
        send(controller, Command.BrightnessStep(-3))
        assertEquals(7, controller.state.value.brightness)
        val restarted = CarController(FakeEngine(), FakeDevice(), store, FakeSource(), FakeCamera(), backgroundScope)
        runCurrent()
        assertEquals(7, restarted.state.value.brightness)
    }

    @Test fun aFreshInstallStartsAtFullBrightness() = runTest {
        assertEquals(BRIGHTNESS_MAX, controller().state.value.brightness)
    }

    @Test fun brightnessStepClamps() = runTest {
        val controller = controller()
        assertEquals(BRIGHTNESS_MAX, controller.state.value.brightness)
        send(controller, Command.BrightnessStep(1))
        assertEquals(10, controller.state.value.brightness)
        send(controller, Command.BrightnessStep(-3))
        assertEquals(7, controller.state.value.brightness)
        send(controller, Command.BrightnessStep(-100))
        assertEquals(0, controller.state.value.brightness)
        send(controller, Command.BrightnessStep(-1))
        assertEquals(0, controller.state.value.brightness)
    }

    // --- Position ticker and saving ---

    @Test fun positionTicksOncePerSecond() = runTest {
        val controller = playing("a")
        val seen = mutableListOf<PlayerState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.state.collect { seen += it } }
        seen.clear()
        repeat(3) {
            engine.positionMs += 1_000
            advanceTimeBy(999)
            runCurrent()
            assertEquals(it, seen.size)
            advanceTimeBy(1)
            runCurrent()
        }
        assertEquals(listOf(1_000L, 2_000L, 3_000L), seen.map { it.positionMs })
    }

    @Test fun positionSavedEveryFiveSeconds() = runTest {
        val controller = playing("a")
        engine.positionMs = 7_000
        advanceTimeBy(4_999)
        runCurrent()
        assertEquals(0L, store.position("a"))
        advanceTimeBy(1)
        runCurrent()
        assertEquals(7_000L, store.position("a"))
        engine.positionMs = 12_000
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(12_000L, store.position("a"))
        assertEquals(12_000L, controller.state.value.positionMs)
    }

    @Test fun tickerStopsWhilePausedAndRestartsOnPlay() = runTest {
        val controller = playing("a")
        engine.positionMs = 3_000
        send(controller, Command.Pause)
        val seen = mutableListOf<PlayerState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.state.collect { seen += it } }
        seen.clear()
        engine.positionMs = 9_000 // would show up if anything still ticked
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(seen.isEmpty())
        assertEquals(3_000L, store.position("a"))

        send(controller, Command.Play)
        seen.clear()
        engine.positionMs = 10_000
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(10_000L), seen.map { it.positionMs })
    }

    @Test fun tickerStopsAtTheEndOfTheSection() = runTest {
        val controller = playing("c")
        send(controller, Command.Next)
        engine.positionMs = 5_000
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(0L, controller.state.value.positionMs)
        assertNull(controller.state.value.videoId)
    }

    @Test fun thereIsOnlyEverOneTicker() = runTest {
        val controller = playing("a") // t = 0: ticks at 1 000, 2 000, ...
        advanceTimeBy(500)
        runCurrent()
        // t = 500: pausing and resuming restarts the ticker (ticks at 1 500, 2 500, ...); switching keeps it.
        send(controller, Command.Pause, Command.Play)
        send(controller, Command.PlayVideo("b"), Command.Next, Command.Previous)
        val seen = mutableListOf<PlayerState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.state.collect { seen += it } }
        seen.clear()
        engine.positionMs = 1_111 // published only by a ticker left over from t = 0
        advanceTimeBy(500)
        runCurrent()
        engine.positionMs = 2_222
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf(2_222L), seen.map { it.positionMs })
    }

    @Test fun cancellingTheScopeSavesThePosition() = runTest {
        val job = Job(backgroundScope.coroutineContext[Job])
        val controller = controller(scope = backgroundScope + job)
        send(controller, Command.PlayVideo("a"))
        engine.positionMs = 21_000
        job.cancel()
        runCurrent()
        assertEquals(21_000L, store.position("a"))
        controller.handle(Command.Next) // never throws, even after the scope is gone
        runCurrent()
        assertEquals("a", controller.state.value.videoId)
    }

    // --- Ordering ---

    @Test fun commandsApplyInArrivalOrder() = runTest {
        val controller = controller()
        send(controller, Command.PlayVideo("c"), Command.PlayVideo("a"), Command.Next)
        assertEquals("b", controller.state.value.videoId)
        assertEquals(3, engine.loadCount)
    }

    // --- Wake requests ---

    @Test fun playEmitsWakeRequest() = runTest {
        store.lastVideoId = "a"
        val controller = controller()
        var wakes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { controller.wakeRequests.collect { wakes++ } }
        send(controller, Command.Play)
        assertEquals(1, wakes)
        send(controller, Command.TogglePlay)
        assertEquals(2, wakes)
        send(controller, Command.PlayVideo("b"))
        assertEquals(3, wakes)
        send(controller, Command.Pause, Command.Next, Command.SeekBy(1_000), Command.VolumeStep(1))
        assertEquals(3, wakes)
    }

    @Test fun wakeRequestsDoNotBlockWithoutCollectors() = runTest {
        val controller = controller()
        repeat(100) { controller.handle(Command.PlayVideo(if (it % 2 == 0) "a" else "b")) }
        runCurrent()
        assertEquals("b", controller.state.value.videoId)
        assertEquals(100, engine.loadCount)
    }

    // --- Library ---

    @Test fun refreshBumpsRevisionOnlyWhenTheLibraryChanges() = runTest {
        val source = FakeSource()
        val controller = controller(source)
        assertEquals(1, controller.state.value.libraryRevision)
        controller.refreshLibrary()
        assertEquals(1, controller.state.value.libraryRevision)
        source.files = source.files.reversed()
        controller.refreshLibrary()
        assertEquals(1, controller.state.value.libraryRevision)
        source.files = listOf(video("a"), video("b"))
        controller.refreshLibrary()
        assertEquals(2, controller.state.value.libraryRevision)
        assertEquals(2, controller.library().revision)
        assertEquals(listOf("a", "b"), controller.library().sections.single().videos.map { it.id })
    }

    @Test fun aScanThatFailsLeavesTheLibraryAsItWas() = runTest {
        val source = FakeSource()
        val controller = controller(source)
        source.fails = true
        assertFalse(controller.refreshLibrary())
        assertEquals(1, controller.state.value.libraryRevision)
        assertEquals(listOf("a", "b", "c"), controller.library().sections.single().videos.map { it.id })
        assertTrue("$errors", errors.single() is IOException)
        source.fails = false
        source.files = listOf(video("a"))
        assertTrue(controller.refreshLibrary())
        assertEquals(listOf("a"), controller.library().sections.single().videos.map { it.id })
    }

    @Test fun libraryCarriesPositionsAndContinue() = runTest {
        val controller = playing("b")
        engine.positionMs = 8_000
        send(controller, Command.Pause)
        val library = controller.library()
        assertEquals("b", library.continueVideoId)
        assertEquals(8_000L, library.sections.single().videos.single { it.id == "b" }.positionMs)
    }

    @Test fun fileOfKnownAndUnknownVideos() = runTest {
        val controller = controller()
        assertEquals(video("a"), controller.fileOf("a"))
        assertNull(controller.fileOf("zzz"))
    }
}
