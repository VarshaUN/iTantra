package com.itantra.transceiver

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ChunkProtocolUnitTest {

    @Test
    fun chunkCreationIndexingOrderingAndReassembly_500B_1KB_2KB() {
        val sizes = listOf(500, 1024, 2048)
        val clock = AtomicLong(1_000_000L)

        for (size in sizes) {
            val messageId = "sess-$size"
            val payload = TestProtocol.generateDeterministicPayload(messageId, size)
            assertEquals(size, payload.size)

            val encodedChunks = TestProtocol.encodeChunkedMessage(
                sessionId = "sess",
                sequenceNumber = 1,
                messageId = messageId,
                payloadBytes = payload,
                chunkPayloadSize = 128
            )
            val expectedTotal = (size + 127) / 128
            assertEquals(expectedTotal, encodedChunks.size)

            val reassembler = ChunkReassemblerEngine(nanoTimeProvider = { clock.addAndGet(500_000L) })
            var finalResult: ChunkReassemblerEngine.ProcessResult.Completed? = null

            encodedChunks.forEachIndexed { idx, chunk ->
                val parsed = TestProtocol.parseChunkFrame(chunk.wireLine)
                assertNotNull(parsed)
                assertEquals(idx, parsed!!.chunkIndex)
                assertEquals(expectedTotal, parsed.totalChunks)
                assertEquals(size, parsed.totalMessageBytes)

                val res = reassembler.onChunkReceived(parsed)
                if (idx < expectedTotal - 1) {
                    assertTrue(res is ChunkReassemblerEngine.ProcessResult.Buffered)
                } else {
                    assertTrue(res is ChunkReassemblerEngine.ProcessResult.Completed)
                    finalResult = res as ChunkReassemblerEngine.ProcessResult.Completed
                }
            }

            assertNotNull(finalResult)
            assertTrue(finalResult!!.checksumValid)
            assertArrayEquals(payload, finalResult!!.reconstructedBytes)
            assertEquals(0, finalResult!!.ack.duplicateChunks)
            assertEquals(0, finalResult!!.ack.outOfOrderChunks)
            assertEquals(0, finalResult!!.ack.missingChunks)
        }
    }

    @Test
    fun duplicateAndOutOfOrderChunkDetection_stillReconstructsValidMessage() {
        val clock = AtomicLong(10_000_000L)
        val payload = TestProtocol.generateDeterministicPayload("s1-1", 500)
        val chunks = TestProtocol.encodeChunkedMessage("s1", 1, "s1-1", payload, chunkPayloadSize = 128)
        assertEquals(4, chunks.size)

        val parsed = chunks.map { TestProtocol.parseChunkFrame(it.wireLine)!! }
        val reassembler = ChunkReassemblerEngine(nanoTimeProvider = { clock.addAndGet(1_000_000L) })

        // Order: 0, 2 (out-of-order), 2 (duplicate), 1 (fills gap), 3 (completes)
        assertTrue(reassembler.onChunkReceived(parsed[0]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.onChunkReceived(parsed[2]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.onChunkReceived(parsed[2]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.onChunkReceived(parsed[1]) is ChunkReassemblerEngine.ProcessResult.Buffered)

        val result = reassembler.onChunkReceived(parsed[3]) as ChunkReassemblerEngine.ProcessResult.Completed
        assertTrue(result.checksumValid)
        assertArrayEquals(payload, result.reconstructedBytes)
        assertEquals(1, result.ack.duplicateChunks)
        assertEquals(1, result.ack.outOfOrderChunks)
    }

    @Test
    fun missingChunkAndIncompleteMessageTimeout_areDetected() {
        val clock = AtomicLong(1_000_000_000L)
        val payload = TestProtocol.generateDeterministicPayload("s1-5", 500)
        val chunks = TestProtocol.encodeChunkedMessage("s1", 5, "s1-5", payload, chunkPayloadSize = 128)
        val parsed = chunks.map { TestProtocol.parseChunkFrame(it.wireLine)!! }

        val reassembler = ChunkReassemblerEngine(
            nanoTimeProvider = { clock.get() },
            incompleteTimeoutNanos = 2_000_000_000L
        )

        // Deliver only chunks 0 and 2 (chunks 1 and 3 are missing)
        assertTrue(reassembler.onChunkReceived(parsed[0]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.onChunkReceived(parsed[2]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.expireIncomplete().isEmpty())

        clock.addAndGet(2_500_000_000L)
        val expired = reassembler.expireIncomplete()
        assertEquals(1, expired.size)
        assertEquals("s1-5", expired[0].messageId)
        assertEquals(4, expired[0].totalChunks)
        assertEquals(2, expired[0].receivedChunks)
        assertEquals(2, expired[0].missingChunks)
    }

    @Test
    fun checksumMismatch_isDetectedAndRejected() {
        val clock = AtomicLong(1_000_000L)
        val payload = TestProtocol.generateDeterministicPayload("s1-9", 500)
        val chunks = TestProtocol.encodeChunkedMessage("s1", 9, "s1-9", payload, chunkPayloadSize = 250)
        val parsed0 = TestProtocol.parseChunkFrame(chunks[0].wireLine)!!
        val parsed1 = TestProtocol.parseChunkFrame(chunks[1].wireLine)!!

        // Corrupt a byte inside chunk 1 while updating its chunk declared length so frame parses.
        val corruptedData = "Z" + parsed1.data.drop(1)
        val corruptedChunk1 = parsed1.copy(data = corruptedData)

        val reassembler = ChunkReassemblerEngine(nanoTimeProvider = { clock.addAndGet(100_000L) })
        assertTrue(reassembler.onChunkReceived(parsed0) is ChunkReassemblerEngine.ProcessResult.Buffered)

        val res = reassembler.onChunkReceived(corruptedChunk1) as ChunkReassemblerEngine.ProcessResult.Completed
        assertFalse(res.checksumValid)
        assertFalse(res.ack.checksumValid)

        val encodedAck = TestProtocol.encodeChunkAck(res.ack)
        val parsedAck = TestProtocol.parseChunkAck(encodedAck)
        assertNotNull(parsedAck)
        assertFalse(parsedAck!!.checksumValid)
    }

    @Test
    fun multipleSimultaneousMessageIds_interleavedChunksReassembleIndependently() {
        val clock = AtomicLong(0L)
        val payloadA = TestProtocol.generateDeterministicPayload("msgA", 500)
        val payloadB = TestProtocol.generateDeterministicPayload("msgB", 500)
        val chunksA = TestProtocol.encodeChunkedMessage("s1", 1, "msgA", payloadA, 200)
            .map { TestProtocol.parseChunkFrame(it.wireLine)!! }
        val chunksB = TestProtocol.encodeChunkedMessage("s1", 2, "msgB", payloadB, 200)
            .map { TestProtocol.parseChunkFrame(it.wireLine)!! }

        val reassembler = ChunkReassemblerEngine(nanoTimeProvider = { clock.addAndGet(1_000L) })

        // Interleave chunks from msgA and msgB
        assertTrue(reassembler.onChunkReceived(chunksA[0]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.onChunkReceived(chunksB[0]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.onChunkReceived(chunksA[1]) is ChunkReassemblerEngine.ProcessResult.Buffered)
        assertTrue(reassembler.onChunkReceived(chunksB[1]) is ChunkReassemblerEngine.ProcessResult.Buffered)

        val resB = reassembler.onChunkReceived(chunksB[2]) as ChunkReassemblerEngine.ProcessResult.Completed
        val resA = reassembler.onChunkReceived(chunksA[2]) as ChunkReassemblerEngine.ProcessResult.Completed

        assertTrue(resA.checksumValid)
        assertTrue(resB.checksumValid)
        assertArrayEquals(payloadA, resA.reconstructedBytes)
        assertArrayEquals(payloadB, resB.reconstructedBytes)
    }

    @Test
    fun invalidChunkMetadata_isRejected() {
        // Negative chunk index
        assertNull(TestProtocol.parseChunkFrame("\u0002ITANTRA:C|s1|1|m1|-1|2|100|00000000|4|abcd"))
        // chunkIndex >= totalChunks
        assertNull(TestProtocol.parseChunkFrame("\u0002ITANTRA:C|s1|1|m1|2|2|100|00000000|4|abcd"))
        // totalChunks == 0
        assertNull(TestProtocol.parseChunkFrame("\u0002ITANTRA:C|s1|1|m1|0|0|100|00000000|4|abcd"))
        // Mismatched declared payload length (says 10, actual 4)
        assertNull(TestProtocol.parseChunkFrame("\u0002ITANTRA:C|s1|1|m1|0|2|100|00000000|10|abcd"))
        // Invalid CRC32 hex length
        assertNull(TestProtocol.parseChunkFrame("\u0002ITANTRA:C|s1|1|m1|0|2|100|1234|4|abcd"))
    }

    @Test
    fun partialRfcommStreamReads_andCoalescedFrames_preserveBoundaries() {
        val msg1 = TestProtocol.encodeChunkedMessage(
            "s1",
            1,
            "s1-1",
            TestProtocol.generateDeterministicPayload("s1-1", 200),
            chunkPayloadSize = 100
        )[0].wireLine
        val msg2 = "Normal chat message"
        val combinedBytes = "$msg1\n$msg2\r\n".toByteArray(StandardCharsets.UTF_8)

        // Custom InputStream returning at most 3 bytes per read() call to simulate fragmented RFCOMM reads.
        val chunkedInput = object : InputStream() {
            private val backing = ByteArrayInputStream(combinedBytes)
            override fun read(): Int = backing.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                return backing.read(b, off, len.coerceAtMost(3))
            }
        }

        val receivedLines = mutableListOf<String>()
        val decoder = StreamLineDecoder(chunkedInput, readBufferSize = 7)
        val eof = decoder.readLines { line -> receivedLines.add(line) }

        assertTrue(eof)
        assertEquals(listOf(msg1, msg2), receivedLines)
    }

    @Test
    fun controller_retriesTimedOutMessageAndTracksRetransmission() {
        val clock = AtomicLong(1_000_000_000L)
        val completionLatch = CountDownLatch(1)
        val msgAttempts = AtomicInteger(0)
        val reassembler = ChunkReassemblerEngine(nanoTimeProvider = { clock.get() })
        lateinit var controller: TestLabController

        val transport = object : TestLabController.Transport {
            override fun getTransportMode(): TransportMode = TransportMode.RFCOMM
            override fun isConnected(): Boolean = true
            override fun getLocalDeviceName(): String = "S23"
            override fun getRemoteDeviceName(): String = "A50"
            override fun getNegotiatedMtu(): Int? = null
            override fun getLastRssiDbm(): Int? = null

            override fun sendProtocolLineSync(wireLine: String): Boolean {
                val frame = TestProtocol.parseChunkFrame(wireLine)!!
                if (frame.chunkIndex == 0) {
                    val attempt = msgAttempts.incrementAndGet()
                    if (attempt == 1) {
                        // Advance clock past 200ms timeout on first attempt so retry triggers.
                        clock.addAndGet(250_000_000L)
                        return true
                    }
                }
                if (msgAttempts.get() >= 2) {
                    val res = reassembler.onChunkReceived(frame)
                    if (res is ChunkReassemblerEngine.ProcessResult.Completed) {
                        clock.addAndGet(12_000_000L)
                        controller.onChunkAckReceived(res.ack)
                    }
                }
                return true
            }
        }

        var latest = TestLabSnapshot()
        controller = TestLabController(
            transport = transport,
            nanoTimeProvider = { clock.get() },
            dispatchToUi = { it() },
            onSnapshotChanged = { snap ->
                latest = snap
                if (!snap.isRunning && snap.records.size == 1 &&
                    snap.records[0].ackStatus != AckStatus.PENDING
                ) {
                    completionLatch.countDown()
                }
            }
        )

        assertTrue(
            controller.startTest(
                TestLabConfig(
                    messageCount = 1,
                    messageSizeBytes = 500,
                    chunkPayloadSizeBytes = 250,
                    delayMs = 0L,
                    ackTimeoutMs = 200L,
                    maxRetries = 1
                )
            )
        )
        assertTrue(completionLatch.await(3, TimeUnit.SECONDS))

        assertEquals(1, latest.stats.successfullyReconstructed)
        assertEquals(1, latest.stats.retransmissions)
        assertEquals(2, latest.records[0].attempts)
        assertTrue(latest.records[0].checksumValid == true)
        controller.shutdown()
    }
}
