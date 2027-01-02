package app.backseat.remote.nas

import app.backseat.protocol.NasPlace
import app.backseat.protocol.NasProblem
import app.backseat.protocol.NasReply
import app.backseat.protocol.NasRequest
import app.backseat.protocol.NasShow
import app.backseat.protocol.NasStatus
import app.backseat.remote.net.NasLink
import app.backseat.remote.net.NasLinkException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NasPanelTest {
    /** A player that signs in with the right password, and has two folders deep. */
    private class Player {
        var status = NasStatus()
        val asked = mutableListOf<NasRequest>()
        var fails = false
        var latencyMs = 0L
        var open = 0

        fun link() = object : NasLink {
            init { open++ }
            override suspend fun ask(request: NasRequest): NasReply {
                if (fails) throw NasLinkException("gone")
                delay(latencyMs)
                asked += request
                when (request) {
                    NasRequest.Status -> Unit
                    NasRequest.Find -> return NasReply.Places(listOf(NasPlace("Home", "10.0.0.2")))
                    is NasRequest.SignIn -> if (request.password != "right") return NasReply.Failed(NasProblem.Refused) else status = NasStatus(request.address, request.share)
                    is NasRequest.Folders -> return NasReply.Inside(if (request.path.isEmpty()) listOf("TV") else listOf("Krtek"))
                    is NasRequest.Use -> status = status.copy(root = request.path, shows = listOf(NasShow("Krtek", 2, 10, 10)))
                    is NasRequest.Want -> status = status.copy(shows = status.shows.map { if (it.name == request.show) it.copy(wanted = request.wanted) else it })
                    NasRequest.Forget -> status = NasStatus()
                }
                return NasReply.Now(status)
            }
            override fun close() { open-- }
        }
    }

    private val player = Player()
    private val panel = NasPanel { player.link() }
    private val ui get() = panel.ui.value
    private fun TestScope.open() = backgroundScope.launch { panel.run() }.also { runCurrent() }

    @Test fun fromNothingToATickedShow() = runTest {
        open()
        assertEquals(listOf("Home"), ui.places?.map { it.name })
        panel.signIn("10.0.0.2", "video", "me", "wrong")
        assertTrue(ui.signingIn)
        runCurrent()
        assertEquals(NasProblem.Refused, ui.problem)
        assertFalse(ui.signingIn)
        panel.signIn("10.0.0.2", "video", "me", "right")
        runCurrent()
        assertNull(ui.problem)
        assertEquals("" to listOf("TV"), ui.at to ui.folders)
        panel.look("TV")
        assertNull(ui.folders)
        runCurrent()
        assertEquals(listOf("Krtek"), ui.folders)
        panel.choose()
        runCurrent()
        assertNull(ui.at)
        panel.want("Krtek", true)
        assertTrue(ui.status!!.shows.single().wanted, "at once")
        runCurrent()
        assertTrue(player.status.shows.single().wanted)
    }

    @Test fun followsThePlayerAndEndsWithTheScreen() = runTest {
        player.status = NasStatus("a", "s", "TV", listOf(NasShow("Krtek")))
        val screen = open()
        player.status = player.status.copy(fetching = "Krtek")
        advanceTimeBy(1_600)
        assertEquals("Krtek", ui.status?.fetching)
        screen.cancel()
        runCurrent()
        assertEquals(0, player.open)
        val asked = player.asked.size
        advanceTimeBy(60_000)
        assertEquals(asked, player.asked.size)
    }

    @Test fun aSecondTickStaysWhileTheFirstIsAnswered() = runTest {
        player.status = NasStatus("a", "s", "TV", listOf(NasShow("Krtek"), NasShow("Pingu")))
        open()
        player.latencyMs = 500
        panel.want("Krtek", true)
        panel.want("Pingu", true)
        repeat(12) {
            advanceTimeBy(100)
            assertEquals(listOf(true, true), ui.status!!.shows.map { it.wanted }, "after ${(it + 1) * 100} ms")
        }
        assertEquals(listOf(true, true), player.status.shows.map { it.wanted })
    }

    @Test fun aLostPlayerIsAskedAgainAndGetsNoOldTicks() = runTest {
        player.status = NasStatus("a", "s", "TV", listOf(NasShow("Krtek")))
        open()
        player.fails = true
        panel.want("Krtek", true)
        runCurrent()
        assertTrue(ui.lost)
        player.fails = false
        advanceTimeBy(2_100)
        assertFalse(ui.lost)
        assertFalse(ui.status!!.shows.single().wanted, "as the player has it")
        assertEquals(1, player.open)
    }

    @Test fun forgettingGoesBackToTheStart() = runTest {
        player.status = NasStatus("a", "s", "TV", listOf(NasShow("Krtek")))
        open()
        panel.forget()
        runCurrent()
        assertNull(player.status.address)
        assertNull(ui.status?.address)
        assertEquals(1, ui.places?.size)
    }

    @Test fun thePasswordIsNotKept() = runTest {
        open()
        panel.signIn("10.0.0.2", "video", "me", "right")
        assertFalse("right" in ui.toString())
        assertFalse("right" in NasRequest.SignIn("a", "b", "c", "right").toString())
    }
}
