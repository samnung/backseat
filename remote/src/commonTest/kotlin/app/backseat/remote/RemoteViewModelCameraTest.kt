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

/** The camera link: its own socket, following `Connected` and `cameraOn`, never touching the control link. */
class RemoteViewModelCameraTest {

    private class Harness(private val scope: TestScope) {
        val connector = FakeConnector().apply {
            answering = setOf(ANDROID)
            clock = { scope.currentTime }
        }
        val pairings = pairingStore(pairingWith(PLAYER_ID))
        val vm = RemoteViewModel(connector, Discovery(connector), FakeHostStore(), pairings, "Test", scope.backgroundScope)
        val ui get() = vm.ui.value
        val frame get() = vm.cameraFrame.value
        val frameId get() = frame?.single()?.toInt()
        val link get() = connector.links.last()
        val camera get() = connector.cameras.last()

        fun connect(state: PlayerState = PlayerState()) {
            vm.start()
            scope.runCurrent()
            link.push(state)
            scope.runCurrent()
        }

        fun push(state: PlayerState) {
            link.push(state)
            scope.runCurrent()
        }

        fun frame(bytes: ByteArray) {
            camera.push(bytes)
            scope.runCurrent()
        }
    }

    private fun TestScope.harness() = Harness(this)

    private val on = PlayerState(cameraOn = true)
    private val off = PlayerState(cameraOn = false)

    @Test fun cameraSocketOpensOnlyWhileCameraOn() = runTest {
        val h = harness()
        h.connect(off)
        repeat(5) {
            advanceTimeBy(2_000)
            h.push(off) // the control link stays alive
        }
        assertEquals(0, h.connector.cameraHosts.size)
        assertNull(h.frame)

        h.push(on)
        assertEquals(listOf(ANDROID), h.connector.cameraHosts)
        assertTrue(h.camera.collecting)
        // Further states with the camera on (the position ticks every second) keep the one socket.
        repeat(5) {
            advanceTimeBy(1_000)
            h.frame(byteArrayOf(it.toByte()))
            h.push(on.copy(positionMs = it * 1_000L))
        }
        assertEquals(1, h.connector.cameraHosts.size)
        assertTrue(h.camera.collecting)
    }

    @Test fun theCameraSocketUsesThePairingOfTheLinkInUse() = runTest {
        val h = harness()
        h.connect(on)
        assertEquals(listOf(ANDROID), h.connector.cameraHosts)
        assertSame(h.connector.opens.single().pairing, h.connector.cameraPairings.single())
        assertSame(h.pairings.pairing, h.connector.cameraPairings.single())
    }

    @Test fun noCameraSocketBeforeConnected() = runTest {
        val h = harness()
        h.vm.start()
        runCurrent()
        advanceTimeBy(2_000)
        assertEquals(0, h.connector.cameraHosts.size)
    }

    @Test fun framesReachTheUi() = runTest {
        val h = harness()
        h.connect(on)
        assertNull(h.frame) // the socket is open, nothing has arrived yet: the top area shows the title
        val first = byteArrayOf(1, 2, 3)
        h.frame(first)
        assertSame(first, h.frame)
        val second = byteArrayOf(4, 5)
        h.frame(second)
        assertSame(second, h.frame)
    }

    @Test fun aBurstOfFramesLeavesOnlyTheNewest() = runTest {
        val h = harness()
        h.connect(on)
        val frames = List(100) { ByteArray(1_000) { _ -> it.toByte() } }
        frames.forEach { h.camera.push(it) }
        runCurrent()
        assertSame(frames.last(), h.frame)
    }

    @Test fun frameClearedWhenCameraTurnsOff() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        h.push(off)
        assertNull(h.frame)
        assertTrue(h.camera.closed)
        assertFalse(h.camera.collecting)
        // and it stays closed
        advanceTimeBy(5_000)
        h.push(off)
        advanceTimeBy(5_000)
        assertEquals(1, h.connector.cameraHosts.size)
    }

    @Test fun cameraOnAgainOpensANewSocket() = runTest {
        val h = harness()
        h.connect(on)
        h.push(off)
        h.push(on)
        assertEquals(2, h.connector.cameras.size)
        assertTrue(h.connector.cameras[0].closed)
        assertTrue(h.camera.collecting)
    }

    @Test fun frameClearedOnDisconnect() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        h.link.close()
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.frame)
        assertTrue(h.camera.closed)
        // Not reopened while disconnected...
        advanceTimeBy(999)
        assertEquals(1, h.connector.cameras.size)
        // ...but again once the control link is back and the Android still reports the camera on.
        advanceTimeBy(1)
        runCurrent()
        h.push(on)
        assertEquals(2, h.connector.cameras.size)
        assertTrue(h.camera.collecting)
    }

    @Test fun frameClearedWhenTheControlLinkGoesSilent() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        // Frames keep coming, but the control link says nothing: it is dropped after 6 s, and the camera with it.
        repeat(60) {
            advanceTimeBy(100)
            h.frame(byteArrayOf(it.toByte()))
        }
        runCurrent()
        assertEquals(ConnectionStatus.Searching, h.ui.status)
        assertNull(h.frame)
        assertTrue(h.camera.closed)
    }

    @Test fun versionMismatchClosesTheCamera() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        h.push(on.copy(protocolVersion = 99))
        assertEquals(ConnectionStatus.VersionMismatch, h.ui.status)
        assertNull(h.frame)
        assertTrue(h.camera.closed)
    }

    @Test fun stopClosesTheCameraClearsTheFrameAndNothingRunsAfterwards() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        h.vm.stop()
        assertNull(h.frame) // at once, not when the cancelled coroutines get to run
        runCurrent()
        assertTrue(h.camera.closed)
        advanceTimeBy(60_000)
        assertEquals(1, h.connector.cameraHosts.size)
        assertNull(h.frame)
    }

    @Test fun startAfterStopBeginsTheCameraCleanly() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        h.vm.stop()
        runCurrent()
        // Reopened during Sleep: the Android reports the camera on, and the picture comes back by itself.
        h.connect(PlayerState(sleeping = true, cameraOn = true))
        assertEquals(2, h.connector.cameras.size)
        assertNull(h.frame)
        val next = byteArrayOf(9)
        h.frame(next)
        assertSame(next, h.frame)
        assertTrue(h.connector.cameras[0].closed)
    }

    @Test fun cameraTurnedOnByTheAndroidAfterConnectingIsFollowed() = runTest {
        // During Sleep the Android turns the camera back on only after a new /v3/control socket arrives.
        val h = harness()
        h.connect(PlayerState(sleeping = true, cameraOn = false))
        assertEquals(0, h.connector.cameras.size)
        h.push(PlayerState(sleeping = true, cameraOn = true))
        assertEquals(1, h.connector.cameras.size)
    }

    // The camera link can never hurt the control link.

    @Test fun aCameraSocketThatCannotOpenIsRetriedAfter1sThenEvery2s() = runTest {
        val h = harness()
        h.connector.cameraError = RuntimeException("refused")
        h.connect(on)
        val start = currentTime
        repeat(10) {
            advanceTimeBy(1_000)
            h.push(on) // the control link stays healthy
        }
        val gaps = (listOf(start) + h.connector.cameraOpenTimes.drop(1)).zipWithNext { a, b -> b - a }
        assertEquals(listOf(1_000L, 2_000L, 2_000L, 2_000L), gaps.take(4))
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.connector.opened.size)
        assertNull(h.frame)
    }

    @Test fun cameraFailuresNeverChangeTheStatusNorReconnectNorDelayCommands() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        h.camera.fail()
        runCurrent()
        h.vm.send(Command.Next)
        runCurrent()
        assertEquals(listOf<Command>(Command.Next), h.link.sent)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        h.connector.cameraError = IllegalStateException("anything at all")
        repeat(5) {
            advanceTimeBy(1_000)
            h.push(on)
        }
        h.vm.send(Command.Previous)
        runCurrent()
        assertEquals(listOf(Command.Next, Command.Previous), h.link.sent)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.connector.opened.size) // the control socket was never reopened
        assertTrue(h.connector.cameraHosts.size >= 3)
    }

    @Test fun aClosedCameraSocketIsReopenedAfter1s() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        h.camera.close()
        runCurrent()
        val closedAt = currentTime
        advanceTimeBy(999)
        assertEquals(1, h.connector.cameras.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, h.connector.cameras.size)
        assertEquals(closedAt + 1_000, h.connector.cameraOpenTimes.last())
        // A socket that closes again without a frame waits 2 s; one that delivered a frame starts over at 1 s.
        h.camera.close()
        runCurrent()
        advanceTimeBy(1_999)
        assertEquals(2, h.connector.cameras.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3, h.connector.cameras.size)
        h.frame(byteArrayOf(2))
        h.camera.close()
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(4, h.connector.cameras.size)
    }

    @Test fun noRetriesOnceTheCameraIsOff() = runTest {
        val h = harness()
        h.connector.cameraError = RuntimeException("refused")
        h.connect(on)
        advanceTimeBy(500) // inside the 1 s wait
        h.push(off)
        advanceTimeBy(10_000)
        h.push(off)
        assertEquals(1, h.connector.cameraHosts.size)
    }

    @Test fun noRetriesAfterDisconnect() = runTest {
        val h = harness()
        h.connector.cameraError = RuntimeException("refused")
        h.connect(on)
        h.connector.openError = RuntimeException("control refused too")
        advanceTimeBy(500)
        h.link.close()
        advanceTimeBy(20_000)
        assertEquals(1, h.connector.cameraHosts.size)
    }

    // A frozen picture is worse than none.

    @Test fun noFrameFor3sClearsThePictureAndReopensTheSocket() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        val frameAt = currentTime
        advanceTimeBy(2_999)
        h.push(on)
        assertEquals(1, h.frameId)
        advanceTimeBy(1)
        runCurrent()
        assertNull(h.frame)
        assertTrue(h.connector.cameras[0].closed)
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        // Reopened by the retry rule: 1 s later.
        advanceTimeBy(999)
        assertEquals(1, h.connector.cameras.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, h.connector.cameras.size)
        assertEquals(frameAt + 4_000, h.connector.cameraOpenTimes.last())
        // A new frame brings the picture back.
        h.frame(byteArrayOf(2))
        assertEquals(2, h.frameId)
    }

    @Test fun aSocketThatNeverDeliversIsClosedAfter3sAndRetried() = runTest {
        val h = harness()
        h.connect(on)
        val openedAt = currentTime
        advanceTimeBy(2_999)
        assertTrue(h.camera.collecting)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(h.camera.closed)
        h.push(on)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, h.connector.cameras.size)
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(h.camera.closed)
        h.push(on)
        advanceTimeBy(2_000) // the second retry in a row waits 2 s
        runCurrent()
        assertEquals(3, h.connector.cameras.size)
        assertEquals(listOf(0L, 4_000L, 9_000L), h.connector.cameraOpenTimes.map { it - openedAt })
        assertEquals(ConnectionStatus.Connected, h.ui.status)
        assertEquals(1, h.connector.opened.size)
    }

    @Test fun aPictureIsNeverOlderThan3sEvenWhileTheSocketIsBeingReopened() = runTest {
        val h = harness()
        h.connect(on)
        h.frame(byteArrayOf(1))
        val frameAt = currentTime
        advanceTimeBy(500)
        h.camera.close() // reopened at 1 500, which then delivers nothing
        runCurrent()
        advanceTimeBy(2_499)
        assertEquals(1, h.frameId) // the last picture stays while it is fresh
        advanceTimeBy(1)
        runCurrent()
        assertEquals(frameAt + 3_000, currentTime)
        assertNull(h.frame)
    }

    @Test fun framesEveryFewHundredMsKeepThePicture() = runTest {
        val h = harness()
        h.connect(on)
        repeat(100) {
            h.frame(byteArrayOf(it.toByte()))
            advanceTimeBy(400)
            if (it % 4 == 0) h.push(on)
        }
        assertEquals(99, h.frameId)
        assertEquals(1, h.connector.cameras.size)
    }

    @Test fun aCommandSentWhileFramesArriveGoesOutAtOnce() = runTest {
        val h = harness()
        h.connect(on)
        repeat(50) { h.camera.push(ByteArray(64 * 1024)) }
        h.vm.send(Command.TogglePlay)
        runCurrent()
        assertEquals(listOf<Command>(Command.TogglePlay), h.link.sent)
    }
}
