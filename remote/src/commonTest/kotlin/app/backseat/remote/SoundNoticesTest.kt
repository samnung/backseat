package app.backseat.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a locked phone says about the sound, on a system that would let it fall silent unnoticed. */
class SoundNoticesTest {

    private class FakeNotifier(private val scope: TestScope) : SoundNotifier {
        var asked = 0
        var shown: SoundNotice? = null
        var alerts = 0

        /** The notice the system will show by itself, and when. */
        var planned: Pair<Long, SoundNotice>? = null

        override fun ask() {
            asked++
        }

        override fun show(notice: SoundNotice?) {
            shown = notice
            if (notice != null) alerts++
        }

        override fun plan(notice: SoundNotice, seconds: Int) {
            planned = scope.currentTime + seconds * 1_000 to notice
        }

        override fun cancelPlan() {
            planned = null
        }
    }

    private val sound = MutableStateFlow<SoundStatus?>(SoundStatus.Off)
    private val away = MutableStateFlow(false)

    private fun TestScope.told(): FakeNotifier {
        val notifier = FakeNotifier(this)
        backgroundScope.launch { tellAboutSound(sound, away, notifier) }
        runCurrent()
        return notifier
    }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun asksWhenTheSoundIsTurnedOnAndNotBefore() = runTest {
        val notifier = told()
        pass(60_000)
        assertEquals(0, notifier.asked)
        assertNull(notifier.planned)
        sound.value = SoundStatus.On
        pass(1)
        assertEquals(1, notifier.asked)
        sound.value = SoundStatus.Lost
        pass(1)
        sound.value = SoundStatus.On
        pass(1)
        assertEquals(1, notifier.asked)
    }

    @Test fun theVolumeTurnedOffWhileAwayIsToldOnceAndTakenBack() = runTest {
        val notifier = told()
        sound.value = SoundStatus.On
        away.value = true
        pass(10_000)
        assertNull(notifier.shown)
        sound.value = SoundStatus.Muted
        pass(3_000)
        assertEquals(SoundNotice.VolumeOff, notifier.shown)
        pass(120_000)
        assertEquals(1, notifier.alerts)
        sound.value = SoundStatus.On
        pass(1)
        assertNull(notifier.shown)
    }

    @Test fun aVolumeThatIsOffOnlyInPassingIsNotTold() = runTest {
        val notifier = told()
        away.value = true
        sound.value = SoundStatus.Muted
        pass(2_000)
        sound.value = SoundStatus.On
        pass(10_000)
        assertEquals(0, notifier.alerts)
    }

    @Test fun nothingHeardIsToldWhileAway() = runTest {
        val notifier = told()
        away.value = true
        sound.value = SoundStatus.Lost
        pass(3_000)
        assertEquals(SoundNotice.NothingHeard, notifier.shown)
    }

    @Test fun inFrontTheScreenSaysItAndOnceLeftTheNoticeDoes() = runTest {
        val notifier = told()
        sound.value = SoundStatus.Muted
        pass(60_000)
        assertEquals(0, notifier.alerts)
        away.value = true
        pass(3_000)
        assertEquals(SoundNotice.VolumeOff, notifier.shown)
        away.value = false
        pass(1)
        assertNull(notifier.shown)
    }

    /** Suspended or ended by the system the app can say nothing any more: the notice must be with the system already. */
    @Test fun aListeningAppThatStopsRunningIsToldByTheSystem() = runTest {
        val notifier = told()
        for (status in listOf(SoundStatus.On, SoundStatus.Muted, SoundStatus.Lost)) {
            sound.value = status
            repeat(100) {
                pass(3_000)
                val (at, notice) = notifier.planned!!
                assertEquals(SoundNotice.Stopped, notice)
                assertTrue(at - currentTime in 30_000..60_000, "$status: in ${at - currentTime}")
            }
        }
    }

    @Test fun turnedOffNothingIsLeftToTell() = runTest {
        val notifier = told()
        away.value = true
        sound.value = SoundStatus.Lost
        pass(5_000)
        sound.value = SoundStatus.Off
        pass(1)
        assertNull(notifier.shown)
        assertNull(notifier.planned)
        pass(120_000)
        assertNull(notifier.planned)
    }

    /** Left over from a run the system ended. */
    @Test fun startingAnewTakesBackWhatWasTold() = runTest {
        val notifier = FakeNotifier(this).apply { shown = SoundNotice.Stopped }
        backgroundScope.launch { tellAboutSound(sound, away, notifier) }
        runCurrent()
        assertNull(notifier.shown)
    }
}
