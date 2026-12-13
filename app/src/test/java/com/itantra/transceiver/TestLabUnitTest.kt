package com.itantra.transceiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class TestLabUnitTest {

    @Test
    fun encodeAndParseTestMessage_exact100BytesAndValidatesIntegrity() {
        val encoded = TestProtocol.encodeTestMessage(
            sessionId = "sess1234",
            sequenceNumber = 7,
            messageId = "sess1234-7",
            targetSizeBytes = 100
        )

        assertEquals(100, encoded.actualByteSize)
        assertEquals(100, encoded.wireLine.toByteArray(StandardCharsets.UTF_8).size)
        assertTrue(TestProtocol.isProtocolFrame(encoded.wireLine))

        val parsed = TestProtocol.parseTestMessage(encoded.wireLine)
        assertNotNull(parsed)
        assertEquals("sess1234", parsed!!.sessionId)
        assertEquals(7, parsed.sequenceNumber)
        assertEquals("sess1234-7", parsed.messageId)

        val truncated = encoded.wireLine.dropLast(1)
        assertNull(TestProtocol.parseTestMessage(truncated))
    }

    @Test
    fun normalChatMessages_doNotCollideWithProtocolFrames() {
        val normalChat = "Hello Phone B! Testing 100 bytes | ack | test"
        assertFalse(TestProtocol.isProtocolFrame(normalChat))
        assertNull(TestProtocol.parseTestMessage(normalChat))
        assertNull(TestProtocol.parseAck(normalChat))
        assertNull(TestProtocol.parseChunkFrame(normalChat))
        assertNull(TestProtocol.parseChunkAck(normalChat))
    }

    @Test
    fun encodeAndParseAck_roundTripsCleanly() {
        val ackWire = TestProtocol.encodeAck(
            sessionId = "ab12cd34",
            sequenceNumber = 42,
            messageId = "ab12cd34-42"
        )
        assertTrue(TestProtocol.isProtocolFrame(ackWire))
        val parsed = TestProtocol.parseAck(ackWire)
        assertNotNull(parsed)
        assertEquals("ab12cd34", parsed!!.sessionId)
        assertEquals(42, parsed.sequenceNumber)
        assertEquals("ab12cd34-42", parsed.messageId)
    }

    @Test
    fun statisticsCalculator_computesMinMaxAvgMedianAndEstimate() {
        val records = listOf(
            TestMessageRecord(1, "s-1", 100, 1, 1, SendStatus.SENT, AckStatus.ACKED, true, true, 10_000_000L),
            TestMessageRecord(2, "s-2", 100, 1, 1, SendStatus.SENT, AckStatus.ACKED, true, true, 20_000_000L),
            TestMessageRecord(3, "s-3", 100, 1, 1, SendStatus.SENT, AckStatus.ACKED, true, true, 40_000_000L),
            TestMessageRecord(4, "s-4", 100, 1, 1, SendStatus.SENT, AckStatus.ACKED, true, true, 90_000_000L),
            TestMessageRecord(5, "s-5", 100, 1, 1, SendStatus.SENT, AckStatus.TIMEOUT, false, null, null)
        )

        val stats = TestStatisticsCalculator.compute(records)
        assertEquals(5, stats.totalSent)
        assertEquals(4, stats.successfulAcks)
        assertEquals(4, stats.successfullyReconstructed)
        assertEquals(1, stats.failedOrTimedOut)
        assertEquals(80.0, stats.deliverySuccessPercent, 0.01)
        assertEquals(10.0, stats.minRttMs!!, 0.01)
        assertEquals(90.0, stats.maxRttMs!!, 0.01)
        assertEquals(40.0, stats.averageRttMs!!, 0.01)
        assertEquals(30.0, stats.medianRttMs!!, 0.01)
        assertEquals(20.0, stats.estimatedOneWayLatencyMs!!, 0.01)
    }

    @Test
    fun controller_deduplicatesAcks_handlesSendFailureAndTimeout_andExportsExtendedCsv() {
        val fakeClock = AtomicLong(1_000_000_000L)
        val completionLatch = CountDownLatch(1)
        lateinit var controller: TestLabController
        val reassembler = ChunkReassemblerEngine(nanoTimeProvider = { fakeClock.get() })

        val transport = object : TestLabController.Transport {
            override fun getTransportMode(): TransportMode = TransportMode.BLE
            override fun isConnected(): Boolean = true
            override fun getLocalDeviceName(): String = "PixelA"
            override fun getRemoteDeviceName(): String = "GalaxyB"
            override fun getNegotiatedMtu(): Int = 247
            override fun getLastRssiDbm(): Int = -58

            override fun sendProtocolLineSync(wireLine: String): Boolean {
                val frame = TestProtocol.parseChunkFrame(wireLine)!!
                return when (frame.sequenceNumber) {
                    1 -> {
                        val res = reassembler.onChunkReceived(frame)
                        if (res is ChunkReassemblerEngine.ProcessResult.Completed) {
                            fakeClock.addAndGet(15_000_000L) // +15 ms RTT
                            controller.onChunkAckReceived(res.ack)
                            fakeClock.addAndGet(50_000_000L)
                            // Duplicate ACK and mismatched-session ACK must be ignored.
                            controller.onChunkAckReceived(res.ack)
                            controller.onChunkAckReceived(res.ack.copy(sessionId = "other-session"))
                        }
                        true
                    }
                    2 -> false // Local send failure must not count as delivered.
                    else -> {
                        // Message 3 sends chunks, never receives ACK -> times out.
                        fakeClock.addAndGet(300_000_000L)
                        true
                    }
                }
            }
        }

        var latest = TestLabSnapshot()
        controller = TestLabController(
            transport = transport,
            nanoTimeProvider = { fakeClock.get() },
            dispatchToUi = { block -> block() },
            onSnapshotChanged = { snap ->
                latest = snap
                if (!snap.isRunning && snap.records.size == 3 &&
                    snap.records.all { it.ackStatus != AckStatus.PENDING }
                ) {
                    completionLatch.countDown()
                }
            },
            batterySampler = { BatterySnapshot(levelPercent = 85, chargeCounterUah = null, currentNowUa = -250000L) },
            deviceInfoProvider = { Pair("Samsung SM-S911B", "Android 14 (API 34)") },
            timestampProvider = { "2026-12-13T11:30:00Z" }
        )

        val started = controller.startTest(
            TestLabConfig(
                messageCount = 3,
                messageSizeBytes = 100,
                chunkPayloadSizeBytes = 128,
                distanceMetres = "2.5",
                delayMs = 0L,
                ackTimeoutMs = 200L,
                maxRetries = 0
            )
        )
        assertTrue(started)
        assertTrue(completionLatch.await(3, TimeUnit.SECONDS))

        assertEquals(2, latest.stats.totalSent)
        assertEquals(1, latest.stats.successfulAcks)
        assertEquals(1, latest.stats.successfullyReconstructed)
        assertEquals(2, latest.stats.failedOrTimedOut)
        assertEquals(15.0, latest.records[0].rttMs!!, 0.01)
        assertEquals(SendStatus.SEND_FAILED, latest.records[1].sendStatus)
        assertEquals(AckStatus.FAILED, latest.records[1].ackStatus)
        assertEquals(AckStatus.TIMEOUT, latest.records[2].ackStatus)

        val csv = controller.buildCsvExport()
        assertTrue(csv.contains("timestamp,transport_mode,device_model,android_version,distance_m"))
        assertTrue(csv.contains("BLE"))
        assertTrue(csv.contains("Samsung SM-S911B"))
        assertTrue(csv.contains("2.5"))
        assertTrue(csv.contains("247"))
        assertTrue(csv.contains("15.00"))
        assertTrue(csv.contains("85"))
        assertTrue(csv.contains("-250000"))

        controller.shutdown()
    }

    @Test
    fun controller_cannotStartWhenDisconnected() {
        val controller = TestLabController(
            transport = object : TestLabController.Transport {
                override fun getTransportMode(): TransportMode = TransportMode.RFCOMM
                override fun isConnected(): Boolean = false
                override fun getLocalDeviceName(): String = "PhoneA"
                override fun getRemoteDeviceName(): String = "PhoneB"
                override fun getNegotiatedMtu(): Int? = null
                override fun getLastRssiDbm(): Int? = null
                override fun sendProtocolLineSync(wireLine: String): Boolean = false
            },
            nanoTimeProvider = { 0L },
            dispatchToUi = { it() },
            onSnapshotChanged = {}
        )

        assertFalse(controller.startTest(TestLabConfig()))
        assertTrue(controller.getSnapshot().statusMessage.contains("Connect"))
        controller.shutdown()
    }
}
