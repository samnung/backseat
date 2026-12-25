package app.backseat.remote

import app.backseat.protocol.Command
import app.backseat.protocol.PlayerState
import app.backseat.remote.net.Discovery
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val ANDROID = "172.20.10.5"

/** Sound from the car: its own socket, the alarm when nothing is heard, and what goes on when the app is left. */
class RemoteViewModelSoundTest {

    private class Harness(private val scope: TestScope) {
        val connector = FakeConnector().apply {
            answering = setOf(ANDROID)
            clock = { scope.currentTime }
        }
        val output = FakeSoundOutput()
        val pairings = pairingStore(pairingWith(PLAYER_ID))
        val vm = RemoteViewModel(
            connector, Discovery(connector), FakeHostStore(), pairings, "Test", scope.backgroundScope, soundOutput = output,
        )
        val link get() = connector.links.last()
        val socket get() = connector.sounds.last()
        var state = PlayerState(soundAvailable = true)

        fun connect(state: PlayerState = this.state) {
            this.state = state
            vm.start()
            scope.runCurrent()
            push(state)
        }

        fun push(state: PlayerState) {
            this.state = state
            link.push(state)
            scope.runCurrent()
        }

        fun sound(on: Boolean) {
            vm.setSound(on)
            scope.runCurrent()
        }

        fun hear(vararg chunks: Int) {
            chunks.forEach { socket.push(byteArrayOf(it.toByte())) }
            scope.runCurrent()
        }

        /** The player is in reach again: the next attempt finds it, and it reports at once. */
        fun comeBack() {
            val links = connector.links.size
            connector.answering = setOf(ANDROID)
            repeat(100) {
                if (connector.links.size > links) return push(state)
                scope.advanceTimeBy(100)
                scope.runCurrent()
            }
            error("no new link within 10 s")
        }

        fun pause() {
            vm.pause()
            scope.runCurrent()
        }

        fun resume() {
            vm.resume()
            scope.runCurrent()
        }

        /** [ms] during which the control link stays alive; with [sound], the sound too. */
        fun pass(ms: Long, sound: Boolean = false) {
            var left = ms
            while (left > 0) {
                val step = minOf(left, 1_000)
                scope.advanceTimeBy(step)
                scope.runCurrent()
                link.push(state)
                if (sound) socket.push(byteArrayOf(0))
                scope.runCurrent()
                left -= step
            }
        }
    }

    private fun TestScope.harness() = Harness(this)

    private val asleep = PlayerState(soundAvailable = true, sleeping = true, cameraOn = true)

    // --- On and off ---

    @Test fun soundIsOffUntilTurnedOn() = runTest {
        val h = harness()
        h.connect()
        h.pass(20_000)
        assertEquals(SoundStatus.Off, h.vm.sound.value)
        assertEquals(0, h.connector.sounds.size)
        assertEquals(0, h.output.starts)
        assertEquals(0, h.output.beeps)
    }

    @Test fun turnedOnItPlaysWhatTheCarSends() = runTest {
        val h = harness()
        h.connect() // the camera is off: sound does not need it
        h.sound(true)
        assertEquals(SoundStatus.On, h.vm.sound.value)
        assertEquals(listOf(ANDROID), h.connector.soundHosts)
        assertSame(h.connector.opens.single().pairing, h.connector.soundPairings.single())
        h.hear(1, 2, 3)
        assertEquals(listOf(1, 2, 3), h.output.played)
        assertEquals(0, h.connector.cameras.size)
        assertTrue(h.link.sent.isEmpty())
    }

    @Test fun turnedOffEverythingAboutItStops() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.sound(false)
        assertEquals(SoundStatus.Off, h.vm.sound.value)
        assertFalse(h.socket.collecting)
        assertFalse(h.output.running)
        h.pass(30_000)
        assertEquals(0, h.output.beeps)
        assertEquals(1, h.connector.sounds.size)
        assertEquals(ConnectionStatus.Connected, h.vm.ui.value.status)
    }

    @Test fun offAndOnAtOnceIsOn() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.vm.setSound(false)
        h.vm.setSound(true)
        runCurrent()
        assertEquals(SoundStatus.On, h.vm.sound.value)
        assertTrue(h.output.running)
        assertTrue(h.socket.collecting)
        assertEquals(2, h.output.starts)
    }

    @Test fun withoutASpeakerThereIsNoSound() = runTest {
        val h = harness()
        val vm = RemoteViewModel(h.connector, Discovery(h.connector), FakeHostStore(), h.pairings, "Test", backgroundScope)
        vm.start()
        runCurrent()
        assertNull(vm.sound.value)
        vm.setSound(true)
        runCurrent()
        assertNull(vm.sound.value)
        assertEquals(0, h.connector.sounds.size)
    }

    // --- Nothing heard ---

    @Test fun aSocketThatClosesOrGoesQuietIsOpenedAgain() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.hear(1)
        h.socket.close()
        runCurrent()
        h.pass(1_000)
        assertEquals(2, h.connector.sounds.size)
        h.hear(2)
        h.pass(4_000) // 3 s of quiet, then a second
        assertEquals(3, h.connector.sounds.size)
        assertFalse(h.connector.sounds[1].collecting)
        h.hear(3)
        assertEquals(listOf(1, 2, 3), h.output.played)
        assertEquals(0, h.output.beeps)
        assertEquals(SoundStatus.On, h.vm.sound.value)
    }

    @Test fun tenSecondsWithoutSoundBeepAndGoOnBeepingUntilItIsBack() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pass(5_000, sound = true)
        h.pass(9_000)
        assertEquals(0, h.output.beeps)
        assertEquals(SoundStatus.On, h.vm.sound.value)
        h.pass(1_000)
        assertEquals(1, h.output.beeps)
        assertEquals(SoundStatus.Lost, h.vm.sound.value)
        h.pass(20_000)
        assertEquals(11, h.output.beeps) // every 2 s
        h.hear(1)
        assertEquals(SoundStatus.On, h.vm.sound.value)
        h.pass(9_000, sound = true)
        assertEquals(11, h.output.beeps)
    }

    @Test fun soundThatNeverStartsBeepsToo() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pass(10_000)
        assertEquals(1, h.output.beeps)
    }

    @Test fun aLostConnectionBeepsAndTheSoundComesBackWithIt() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.hear(1)
        h.connector.answering = emptySet()
        h.link.close()
        h.socket.close()
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(h.output.beeps > 5)
        assertEquals(SoundStatus.Lost, h.vm.sound.value)
        h.comeBack()
        assertTrue(h.socket.collecting)
        h.hear(2)
        assertEquals(listOf(1, 2), h.output.played)
        assertEquals(SoundStatus.On, h.vm.sound.value)
    }

    @Test fun aLostConnectionCanBeSilenced() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.connector.answering = emptySet()
        h.link.close()
        advanceTimeBy(15_000)
        runCurrent()
        val beeps = h.output.beeps
        assertTrue(beeps > 0)
        h.sound(false)
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(beeps, h.output.beeps)
        assertEquals(SoundStatus.Off, h.vm.sound.value)
    }

    @Test fun duringAPhoneCallNothingIsHeardAndAfterItTheSoundIsBackByItself() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.hear(1)
        h.output.speaking = false
        h.pass(60_000, sound = true)
        assertEquals(listOf(1), h.output.played)
        assertEquals(0, h.output.beeps)
        h.output.speaking = true
        h.hear(3)
        assertEquals(listOf(1, 3), h.output.played)
        assertEquals(SoundStatus.On, h.vm.sound.value)
        h.pass(9_000)
        assertEquals(0, h.output.beeps)
        h.pass(1_000)
        assertEquals(1, h.output.beeps)
    }

    /** Pieces that arrive are not enough: a silent phone must not look like a quiet child. */
    @Test fun soundThatArrivesButIsNotPlayedIsNotHeard() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.output.speaking = false
        h.pass(11_000, sound = true)
        assertEquals(SoundStatus.Lost, h.vm.sound.value)
        h.output.speaking = true // the speaker is back, the car is not
        h.pass(2_000)
        assertEquals(1, h.output.beeps)
    }

    // --- The volume all the way down ---

    @Test fun withTheVolumeAllTheWayDownItSaysSo() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pass(5_000, sound = true)
        h.output.muted = true
        h.pass(1_000, sound = true)
        assertEquals(SoundStatus.Muted, h.vm.sound.value)
        h.pass(20_000, sound = true) // the car is heard by the phone, and still not by anybody
        assertEquals(SoundStatus.Muted, h.vm.sound.value)
        h.output.muted = false
        h.pass(1_000, sound = true)
        assertEquals(SoundStatus.On, h.vm.sound.value)
        assertEquals(0, h.output.beeps)
    }

    @Test fun turnedOnWithTheVolumeDownItSaysSoAtOnce() = runTest {
        val h = harness()
        h.connect()
        h.output.muted = true
        h.sound(true)
        assertEquals(SoundStatus.Muted, h.vm.sound.value)
        h.sound(false)
        assertEquals(SoundStatus.Off, h.vm.sound.value)
    }

    @Test fun aCarLostWithTheVolumeDownIsLostOnceTheVolumeIsUp() = runTest {
        val h = harness()
        h.connect()
        h.output.muted = true
        h.sound(true)
        h.pass(15_000)
        assertEquals(SoundStatus.Muted, h.vm.sound.value)
        h.output.muted = false
        h.pass(1_000)
        assertEquals(SoundStatus.Lost, h.vm.sound.value)
        assertTrue(h.output.beeps > 0)
    }

    @Test fun theVolumeIsWatchedWithTheAppLeftToo() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pause()
        h.output.muted = true
        h.pass(1_000, sound = true)
        assertEquals(SoundStatus.Muted, h.vm.sound.value)
    }

    // --- The app left, or the phone locked ---

    @Test fun leftWithSoundOffEverythingStops() = runTest {
        val h = harness()
        h.connect(asleep)
        h.pause()
        assertFalse(h.link.collecting)
        assertFalse(h.connector.cameras.single().collecting)
        assertEquals(ConnectionStatus.Searching, h.vm.ui.value.status)
    }

    @Test fun leftWithSoundOnOnlyTheSoundGoesOn() = runTest {
        val h = harness()
        h.connect(asleep)
        h.sound(true)
        h.pause()
        assertFalse(h.connector.cameras.single().collecting) // so the light in the car goes out
        assertNull(h.vm.cameraFrame.value)
        h.pass(600_000, sound = true)
        h.hear(7)
        assertEquals(7, h.output.played.last())
        assertEquals(1, h.connector.sounds.size)
        assertEquals(1, h.connector.cameras.size)
        assertTrue(h.link.collecting)
        assertEquals(0, h.output.beeps)
    }

    @Test fun backInFrontThePictureOfASleepingChildComesBack() = runTest {
        val h = harness()
        h.connect(asleep)
        h.sound(true)
        h.pause()
        h.pass(60_000, sound = true)
        h.push(asleep.copy(cameraOn = false)) // nobody watched for 30 s
        assertTrue(h.link.sent.isEmpty())
        h.resume()
        assertEquals<List<Command>>(listOf(Command.SetCamera(true)), h.link.sent)
        h.push(asleep)
        assertEquals(2, h.connector.cameras.size)
        assertTrue(h.connector.cameras.last().collecting)
        assertEquals(1, h.connector.links.size)
        assertEquals(1, h.connector.sounds.size) // the sound never stopped
    }

    @Test fun backInFrontAPictureWatchedBeforeComesBackAlsoAwake() = runTest {
        val h = harness()
        h.connect(PlayerState(soundAvailable = true, cameraOn = true))
        h.sound(true)
        h.pause()
        h.push(h.state.copy(cameraOn = false))
        h.resume()
        assertEquals<List<Command>>(listOf(Command.SetCamera(true)), h.link.sent)
    }

    @Test fun backInFrontWithoutAConnectionThePictureComesBackWithIt() = runTest {
        val h = harness()
        h.connect(PlayerState(soundAvailable = true, cameraOn = true))
        h.sound(true)
        h.pause()
        h.connector.answering = emptySet()
        h.link.close()
        advanceTimeBy(5_000)
        h.resume()
        h.pause() // a glance, and back again
        h.resume()
        h.state = h.state.copy(cameraOn = false)
        h.comeBack()
        assertEquals<List<Command>>(listOf(Command.SetCamera(true)), h.link.sent)
        h.push(h.state) // the parent turned it off again: asked for once only
        assertEquals(1, h.link.sent.size)
    }

    @Test fun backInFrontACameraThatWasOffStaysOff() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pause()
        h.resume()
        assertTrue(h.link.sent.isEmpty())
        assertEquals(0, h.connector.cameras.size)
    }

    @Test fun backInFrontSoonThePictureIsJustWatchedAgain() = runTest {
        val h = harness()
        h.connect(asleep)
        h.sound(true)
        h.pause()
        h.pass(2_000, sound = true)
        h.resume()
        assertTrue(h.link.sent.isEmpty())
        assertTrue(h.connector.cameras.last().collecting)
    }

    @Test fun aConnectionLostWhileAwayIsLookedForAndBeeps() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pause()
        h.connector.answering = emptySet()
        h.link.close()
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(h.output.beeps > 20)
        h.comeBack()
        h.hear(5)
        assertEquals(listOf(5), h.output.played)
    }

    @Test fun turnedOffWhileAwayEverythingStops() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pause()
        h.sound(false)
        assertFalse(h.link.collecting)
        assertFalse(h.output.running)
        // and opening the app starts it all afresh, without sound
        h.resume()
        h.push(h.state)
        assertEquals(ConnectionStatus.Connected, h.vm.ui.value.status)
        assertEquals(SoundStatus.Off, h.vm.sound.value)
    }

    @Test fun stoppedForGoodTheSoundIsOffAndStaysOff() = runTest {
        val h = harness()
        h.connect()
        h.sound(true)
        h.pause()
        h.vm.stop()
        runCurrent()
        assertFalse(h.output.running)
        assertFalse(h.socket.collecting)
        assertEquals(SoundStatus.Off, h.vm.sound.value)
        advanceTimeBy(30_000)
        assertEquals(0, h.output.beeps)
        h.connect(asleep)
        assertEquals(SoundStatus.Off, h.vm.sound.value)
        assertTrue(h.connector.cameras.last().collecting) // in front again
    }
}
