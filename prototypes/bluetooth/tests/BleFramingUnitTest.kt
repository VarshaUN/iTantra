package com.itantra.transceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class BleFramingUnitTest {

    @Test
    fun bleServiceUuid_isDistinctFromRfcommServiceUuid() {
        assertNotEquals(BluetoothManager.SERVICE_UUID, BleManager.BLE_SERVICE_UUID)
    }

    @Test
    fun chunkAndReassemble_100ByteTestFrameAtDefaultMtu23() {
        val frame = TestProtocol.encodeTestMessage(
            sessionId = "ble12345",
            sequenceNumber = 1,
            messageId = "ble12345-1",
            targetSizeBytes = 100
        )
        assertEquals(100, frame.actualByteSize)

        val maxChunk = BleFramer.maxPayloadBytesForMtu(BleFramer.DEFAULT_MTU)
        assertEquals(20, maxChunk)

        val chunks = BleFramer.chunkLine(frame.wireLine, maxChunk)
        assertEquals(6, chunks.size)
        assertEquals(20, chunks[0].size)
        assertEquals(20, chunks[4].size)
        assertEquals(1, chunks[5].size)

        val reassembler = BleReassembler()
        val collected = mutableListOf<String>()
        for (chunk in chunks) {
            collected.addAll(reassembler.appendChunk(chunk))
        }

        assertEquals(1, collected.size)
        assertEquals(frame.wireLine, collected[0])

        val parsed = TestProtocol.parseTestMessage(collected[0])
        assertNotNull(parsed)
        assertEquals("ble12345", parsed!!.sessionId)
        assertEquals(1, parsed.sequenceNumber)
    }

    @Test
    fun reassembler_handlesMultiByteUtf8SplitAcrossChunksAndMultipleLinesInOneChunk() {
        val chatLine = "Signal check 🚀 with multi-byte UTF-8 ✨"
        val ackLine = TestProtocol.encodeAck("s1", 99, "s1-99")

        // Force tiny 3-byte chunks so multi-byte emoji UTF-8 sequences split across chunks.
        val chatChunks = BleFramer.chunkLine(chatLine, maxChunkBytes = 3)
        val ackChunks = BleFramer.chunkLine(ackLine, maxChunkBytes = 5)

        val reassembler = BleReassembler()
        val output = mutableListOf<String>()

        for (c in chatChunks) {
            output.addAll(reassembler.appendChunk(c))
        }
        for (c in ackChunks) {
            output.addAll(reassembler.appendChunk(c))
        }

        assertEquals(listOf(chatLine, ackLine), output)

        // Two messages coalesced into a single large notification chunk.
        val combined = ("first\nsecond\r\n").toByteArray(StandardCharsets.UTF_8)
        assertEquals(listOf("first", "second"), reassembler.appendChunk(combined))
    }

    @Test
    fun reassembler_clearDiscardsPartialBuffer() {
        val reassembler = BleReassembler()
        val partial = "partial-without-newline".toByteArray(StandardCharsets.UTF_8)
        assertTrue(reassembler.appendChunk(partial).isEmpty())

        reassembler.clear()
        val next = "fresh-message\n".toByteArray(StandardCharsets.UTF_8)
        assertEquals(listOf("fresh-message"), reassembler.appendChunk(next))
    }

    @Test
    fun chunkLine_withNegotiatedMtu512_sends100ByteTestFrameInSingleChunk() {
        val frame = TestProtocol.encodeTestMessage("s512", 12, "s512-12", 100)
        val maxChunk = BleFramer.maxPayloadBytesForMtu(512)
        assertEquals(509, maxChunk)

        val chunks = BleFramer.chunkLine(frame.wireLine, maxChunk)
        assertEquals(1, chunks.size)
        assertEquals(101, chunks[0].size)
    }
}
