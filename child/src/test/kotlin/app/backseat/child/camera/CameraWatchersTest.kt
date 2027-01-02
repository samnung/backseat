package app.backseat.child.camera

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CameraWatchersTest {

    private var fired = 0

    /** What was said about somebody watching, in order. */
    private val watched = mutableListOf<Boolean>()

    private fun TestScope.watchers() = CameraWatchers(
        backgroundScope, idleMs = 30_000, awayMs = 5_000, onWatched = { watched += it }, onIdle = { fired++ },
    )

    @Test fun watchedFollowsTheFirstAndTheLastWatcher() = runTest {
        val watchers = watchers()
        watchers.joined()
        watchers.joined()
        assertEquals(listOf(true), watched)
        watchers.left()
        advance(60_000)
        assertEquals(listOf(true), watched) // one still watches
        watchers.left()
        advance(4_999)
        assertEquals(listOf(true), watched)
        advance(1)
        assertEquals(listOf(true, false), watched)
        advance(60_000)
        assertEquals(listOf(true, false), watched)
    }

    @Test fun aWatcherBackWithinTheGraceNeverLeft() = runTest {
        val watchers = watchers()
        watchers.joined()
        watchers.left()
        advance(4_000)
        watchers.joined()
        advance(60_000)
        assertEquals(listOf(true), watched)
        watchers.left()
        advance(5_000)
        assertEquals(listOf(true, false), watched)
    }

    @Test fun watchedDoesNotDependOnTheCamera() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        watchers.joined()
        watchers.cameraStopped()
        advance(60_000)
        assertEquals(listOf(true), watched)
    }

    /** Advances virtual time by [ms] and runs whatever is then due. */
    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun idleFiresAfterThirtySecondsWithNoWatcher() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        advance(29_999)
        assertEquals(0, fired)
        advance(1)
        assertEquals(1, fired)
        advance(120_000) // once, not every 30 s
        assertEquals(1, fired)
    }

    @Test fun watcherPreventsIdle() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        watchers.joined()
        advance(120_000)
        assertEquals(0, fired)
    }

    @Test fun watcherBeforeTheCameraStartsPreventsIdle() = runTest {
        val watchers = watchers()
        watchers.joined()
        watchers.cameraStarted()
        advance(120_000)
        assertEquals(0, fired)
    }

    @Test fun countdownRestartsWhenLastWatcherLeaves() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        watchers.joined()
        advance(10_000)
        watchers.left()
        advance(29_999)
        assertEquals(0, fired)
        advance(1) // t = 40 000
        assertEquals(1, fired)
    }

    @Test fun countdownWaitsForTheLastOfSeveralWatchers() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        watchers.joined()
        watchers.joined()
        watchers.left()
        advance(60_000)
        assertEquals(0, fired)
        watchers.left()
        advance(30_000)
        assertEquals(1, fired)
    }

    @Test fun rejoinCancelsCountdown() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        watchers.joined()
        watchers.left() // t = 0
        advance(20_000)
        watchers.joined() // t = 20 000
        advance(60_000)
        assertEquals(0, fired)
    }

    @Test fun noIdleWhenCameraOff() = runTest {
        val watchers = watchers()
        watchers.joined()
        watchers.left()
        advance(60_000)
        assertEquals(0, fired)
    }

    @Test fun stoppingTheCameraCancelsTheCountdown() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        advance(20_000)
        watchers.cameraStopped()
        advance(60_000)
        assertEquals(0, fired)
    }

    @Test fun restartingTheCameraStartsAFreshCountdown() = runTest {
        val watchers = watchers()
        watchers.cameraStarted()
        advance(20_000)
        watchers.cameraStopped()
        watchers.cameraStarted() // t = 20 000
        advance(29_999)
        assertEquals(0, fired)
        advance(1)
        assertEquals(1, fired)
    }

    @Test fun countFollowsJoinsAndLeaves() = runTest {
        val watchers = watchers()
        assertEquals(0, watchers.count)
        watchers.joined()
        watchers.joined()
        assertEquals(2, watchers.count)
        watchers.left()
        assertEquals(1, watchers.count)
        watchers.left()
        assertEquals(0, watchers.count)
    }
}
