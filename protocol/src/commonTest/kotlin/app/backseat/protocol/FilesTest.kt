package app.backseat.protocol

import app.backseat.protocol.secure.SystemCrypto
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilesTest {
    @Test fun requestsAreAsAgreed() {
        assertEquals("""{"type":"List"}""", FileCodec.encode(FileRequest.List).decodeToString())
        assertEquals("""{"type":"Piece","id":"ab","from":5000000000}""", FileCodec.encode(FileRequest.Piece("ab", 5_000_000_000)).decodeToString())
        assertEquals("""{"type":"Sum","id":"ab"}""", FileCodec.encode(FileRequest.Sum("ab")).decodeToString())
        for (request in listOf(FileRequest.List, FileRequest.Piece("ab", 7), FileRequest.Sum("ab"))) {
            assertEquals(request, FileCodec.decodeRequest(FileCodec.encode(request)))
        }
        val begin = FileRequest.Begin("cd", "Cars", "Red car.mp4", 12)
        assertEquals("""{"type":"Begin","mark":"cd","folder":"Cars","name":"Red car.mp4","bytes":12}""", FileCodec.encode(begin).decodeToString())
        assertEquals(begin, FileCodec.decodeRequest(FileCodec.encode(begin)))
        assertEquals(FileRequest.End("00ff"), FileCodec.decodeRequest(FileCodec.encode(FileRequest.End("00ff"))))
        for (bytes in listOf(byteArrayOf(), "{}".encodeToByteArray())) {
            val put = FileCodec.encode(FileRequest.Put(bytes))
            assertEquals(1 + bytes.size, put.size)
            assertContentEquals(bytes, (FileCodec.decodeRequest(put) as FileRequest.Put).bytes)
        }
        for (bad in listOf("", "{}", """{"type":"Delete","id":"ab"}""", """{"type":"Piece","id":"ab"}""")) {
            assertNull(FileCodec.decodeRequest(bad.encodeToByteArray()), bad)
        }
    }

    @Test fun repliesRoundTrip() {
        val listing = FileReply.Listing(listOf(FileEntry("ab", "cd", "Cars", "Red car.mp4", 12)))
        assertEquals(listing, FileCodec.decodeReply(FileCodec.encode(listing)))
        assertEquals(FileReply.Listing(emptyList()), FileCodec.decodeReply(FileCodec.encode(FileReply.Listing(emptyList()))))
        assertEquals(FileReply.Sum("00ff"), FileCodec.decodeReply(FileCodec.encode(FileReply.Sum("00ff"))))
        for (reply in listOf(FileReply.Gone, FileReply.Have(0), FileReply.Have(7), FileReply.Full(9), FileReply.Taken, FileReply.Kept(true), FileReply.Kept(false))) {
            assertEquals(reply, FileCodec.decodeReply(FileCodec.encode(reply)))
        }
        for (bytes in listOf(byteArrayOf(), byteArrayOf(1, 2, 3))) {
            assertContentEquals(bytes, (FileCodec.decodeReply(FileCodec.encode(FileReply.Piece(bytes))) as FileReply.Piece).bytes)
        }
        for (bad in listOf(byteArrayOf(), byteArrayOf(9, 1), byteArrayOf(1, 9))) assertNull(FileCodec.decodeReply(bad))
    }

    @Test fun theSumInPartsIsTheSumOfAll() {
        val data = ByteArray(1_000_000) { (it * 31).toByte() }
        val sum = SystemCrypto.sha256()
        sum.add(data.copyOfRange(0, 1))
        sum.add(ByteArray(0))
        sum.add(data.copyOfRange(1, 700_001))
        sum.add(data.copyOfRange(700_001, data.size))
        assertContentEquals(SystemCrypto.sha256(data), sum.digest())
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", SystemCrypto.sha256().digest().toHexString())
    }

    @Test fun theMarkDependsOnSizeAndBothEnds() {
        val a = byteArrayOf(1, 2)
        val b = byteArrayOf(3, 4)
        val mark = videoMark(100, a, b)
        assertEquals(64, mark.length)
        assertEquals(mark, videoMark(100, a, b))
        assertNotEquals(mark, videoMark(101, a, b))
        assertNotEquals(mark, videoMark(100, b, b))
        assertNotEquals(mark, videoMark(100, a, a))
    }

    @Test fun aTakenNameGetsTheFirstFreeNumber() {
        val there = setOf("a.mp4", "a (2).mp4", "plain", ".x")
        assertEquals(listOf("b.mp4", "a (3).mp4", "plain (2)", ".x (2)"), listOf("b.mp4", "a.mp4", "plain", ".x").map { freeVideoName(it) { n -> n in there } })
    }

    @Test fun onlyPathsBelowTheFolderAreSafe() {
        for ((folder, name) in listOf("" to "a.mp4", "Cars" to "Červené auto.mp4", "Cars/Big" to "1..2: b.mp4")) assertTrue(isSafeVideoPath(folder, name), "$folder $name")
        for ((folder, name) in listOf(
            "" to "", "" to "..", "" to "../a.mp4", "" to "/a.mp4", "" to ".a.mp4", "" to "a\\b.mp4", "" to "a\u0000.mp4",
            ".." to "a.mp4", "/Cars" to "a.mp4", "Cars/" to "a.mp4", "Cars//Big" to "a.mp4", "Cars/../.." to "a.mp4", "" to "a".repeat(241),
        )) assertFalse(isSafeVideoPath(folder, name), "$folder $name")
    }
}
