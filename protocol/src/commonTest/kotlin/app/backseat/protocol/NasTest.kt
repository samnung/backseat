package app.backseat.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NasTest {
    @Test fun everyMessageArrivesAsItWas() {
        val requests = listOf(
            NasRequest.Status, NasRequest.Find, NasRequest.SignIn("nas.local", "Pořady", "me", "heslo-Ž|\"1"),
            NasRequest.Folders("TV/Dětské"), NasRequest.Use(""), NasRequest.Want("Pat a Mat", true), NasRequest.Forget,
        )
        for (request in requests) assertEquals(request, NasCodec.decodeRequest(NasCodec.encode(request)))
        val status = NasStatus("a", "s", "r", listOf(NasShow("Krtek", 3, 10, 4, 2, true)), 5, "Krtek", "01.mp4", 1, 2, NasWait.Remote, NasProblem.Another, 7, true)
        for (reply in listOf(NasReply.Now(status), NasReply.Places(listOf(NasPlace("n", "1.2.3.4"))), NasReply.Inside(listOf("x")), NasReply.Failed(NasProblem.Refused))) {
            assertEquals(reply, NasCodec.decodeReply(NasCodec.encode(reply)))
        }
    }

    @Test fun whatIsNotAMessageIsNull() {
        for (junk in listOf("", "{}", "[]", "{\"type\":\"Nothing\"}", "\u0000")) {
            assertNull(NasCodec.decodeRequest(junk.encodeToByteArray()))
            assertNull(NasCodec.decodeReply(junk.encodeToByteArray()))
        }
    }

    /** A later player may wait for something this remote does not know; that must not end the screen. */
    @Test fun aReasonFromALaterVersionIsLeftOut() {
        val later = """{"type":"Now","status":{"address":"a","wait":"Tuesday","new":1}}"""
        assertEquals(NasReply.Now(NasStatus("a")), NasCodec.decodeReply(later.encodeToByteArray()))
    }
}
