package com.itantra.transceiver

import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class TestLabConfig(
    val messageCount: Int = 100,
    val messageSizeBytes: Int = 100,
    val chunkPayloadSizeBytes: Int = 128,
    val distanceMetres: String = "1.0",
    val maxVerifiedDistanceMetres: String = "",
    val delayMs: Long = 50L,
    val ackTimeoutMs: Long = 3000L,
    val maxRetries: Int = 1
)

data class TestLabSnapshot(
    val isRunning: Boolean = false,
    val sessionId: String = "",
    val timestampIso: String = "",
    val transportMode: TransportMode = TransportMode.RFCOMM,
    val statusMessage: String = "Ready",
    val localDeviceName: String = "This Phone",
    val remoteDeviceName: String = "Unknown",
    val deviceModel: String = "Android",
    val androidVersion: String = "",
    val configuredCount: Int = 100,
    val configuredSizeBytes: Int = 100,
    val chunkPayloadSizeBytes: Int = 128,
    val negotiatedMtu: Int? = null,
    val rssiDbm: Int? = null,
    val distanceMetres: String = "1.0",
    val maxVerifiedDistanceMetres: String = "",
    val delayMs: Long = 50L,
    val totalDurationMs: Long = 0L,
    val connectionAttempts: Int = 0,
    val successfulConnections: Int = 0,
    val disconnectionsDuringTest: Int = 0,
    val batteryBefore: BatterySnapshot? = null,
    val batteryAfter: BatterySnapshot? = null,
    val records: List<TestMessageRecord> = emptyList(),
    val stats: TestSummaryStats = TestStatisticsCalculator.compute(emptyList())
)

/**
 * Thread-safe controller for executing chunked RFCOMM and BLE performance tests,
 * measuring RTT and chunk timing via a monotonic nanosecond clock, handling retries and
 * checksum-verified ACKs, and sampling battery/range telemetry.
 */
class TestLabController(
    private val transport: Transport,
    private val nanoTimeProvider: () -> Long,
    private val dispatchToUi: (() -> Unit) -> Unit,
    private val onSnapshotChanged: (TestLabSnapshot) -> Unit,
    private val batterySampler: () -> BatterySnapshot = { BatterySnapshot() },
    private val deviceInfoProvider: () -> Pair<String, String> = { Pair("Android", "") },
    private val timestampProvider: () -> String = { "" }
) {

    interface Transport {
        fun getTransportMode(): TransportMode
        fun isConnected(): Boolean
        fun getLocalDeviceName(): String
        fun getRemoteDeviceName(): String
        fun getNegotiatedMtu(): Int?
        fun getLastRssiDbm(): Int?
        fun sendProtocolLineSync(wireLine: String): Boolean
    }

    private data class MutableRecord(
        val sequenceNumber: Int,
        val messageId: String,
        val payloadBytes: ByteArray,
        val chunks: List<TestProtocol.EncodedChunk>,
        var attempts: Int = 0,
        var sendStatus: SendStatus = SendStatus.PENDING,
        var ackStatus: AckStatus = AckStatus.PENDING,
        var reconstructed: Boolean = false,
        var checksumValid: Boolean? = null,
        var lastAttemptSentNanoTime: Long? = null,
        var rttNanos: Long? = null,
        var chunkTxNanos: Long = 0L,
        var hasChunkTxTiming: Boolean = false,
        var reassemblyNanos: Long? = null,
        var duplicateChunks: Int = 0,
        var outOfOrderChunks: Int = 0,
        var missingChunks: Int = 0
    ) {
        fun toImmutable(): TestMessageRecord {
            return TestMessageRecord(
                sequenceNumber = sequenceNumber,
                messageId = messageId,
                byteSize = payloadBytes.size,
                totalChunks = chunks.size,
                attempts = attempts,
                sendStatus = sendStatus,
                ackStatus = ackStatus,
                reconstructed = reconstructed,
                checksumValid = checksumValid,
                rttNanos = rttNanos,
                chunkTxNanos = if (hasChunkTxTiming) chunkTxNanos else null,
                reassemblyNanos = reassemblyNanos,
                duplicateChunks = duplicateChunks,
                outOfOrderChunks = outOfOrderChunks,
                missingChunks = missingChunks
            )
        }
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val stateLock = Object()
    private val uiUpdatePending = AtomicBoolean(false)
    private val latestSnapshot = AtomicReference(TestLabSnapshot())

    private var isRunning = false
    private var stopRequested = false
    private var disconnectAborted = false
    private var activeSessionId = ""
    private var activeTimestampIso = ""
    private var activeTransportMode = TransportMode.RFCOMM
    private var activeConfig = TestLabConfig()
    private var localName = "This Phone"
    private var remoteName = "Unknown"
    private var deviceModel = "Android"
    private var androidVersion = ""
    private var activeNegotiatedMtu: Int? = null
    private var activeRssiDbm: Int? = null
    private var testStartNanos = 0L
    private var recordedTotalDurationMs = 0L
    private var batteryBefore: BatterySnapshot? = null
    private var batteryAfter: BatterySnapshot? = null
    private var connectionAttempts = 0
    private var successfulConnections = 0
    private var disconnectionsDuringTest = 0
    private var statusMessage = "Ready"
    private val mutableRecords = mutableListOf<MutableRecord>()

    fun getSnapshot(): TestLabSnapshot = latestSnapshot.get()

    fun recordConnectionAttempt() {
        synchronized(stateLock) {
            connectionAttempts++
            publishSnapshotLocked()
        }
    }

    fun recordSuccessfulConnection() {
        synchronized(stateLock) {
            successfulConnections++
            activeNegotiatedMtu = transport.getNegotiatedMtu()
            activeRssiDbm = transport.getLastRssiDbm()
            publishSnapshotLocked()
        }
    }

    fun startTest(config: TestLabConfig): Boolean {
        val validCount = config.messageCount.coerceAtLeast(1)
        val validSize = config.messageSizeBytes.coerceAtLeast(1)
        val validChunkSize = config.chunkPayloadSizeBytes.coerceAtLeast(1)
        val validDelay = config.delayMs.coerceAtLeast(0L)
        val validTimeout = config.ackTimeoutMs.coerceAtLeast(200L)
        val validRetries = config.maxRetries.coerceIn(0, 5)
        val normalizedConfig = config.copy(
            messageCount = validCount,
            messageSizeBytes = validSize,
            chunkPayloadSizeBytes = validChunkSize,
            delayMs = validDelay,
            ackTimeoutMs = validTimeout,
            maxRetries = validRetries
        )

        val sessionId: String
        synchronized(stateLock) {
            if (isRunning) return false
            if (!transport.isConnected()) {
                statusMessage = "Connect to another phone before starting a test"
                publishSnapshotLocked()
                return false
            }

            sessionId = UUID.randomUUID().toString().take(8)
            isRunning = true
            stopRequested = false
            disconnectAborted = false
            activeSessionId = sessionId
            activeTimestampIso = timestampProvider()
            activeTransportMode = transport.getTransportMode()
            activeConfig = normalizedConfig
            localName = transport.getLocalDeviceName()
            remoteName = transport.getRemoteDeviceName()
            val (model, sdkStr) = deviceInfoProvider()
            deviceModel = model
            androidVersion = sdkStr
            activeNegotiatedMtu = transport.getNegotiatedMtu()
            activeRssiDbm = transport.getLastRssiDbm()
            disconnectionsDuringTest = 0
            batteryBefore = batterySampler()
            batteryAfter = null
            testStartNanos = nanoTimeProvider()
            recordedTotalDurationMs = 0L
            statusMessage = "Running session $sessionId (0/$validCount)..."

            mutableRecords.clear()
            for (seq in 1..validCount) {
                val msgId = "$sessionId-$seq"
                val payload = TestProtocol.generateDeterministicPayload(msgId, validSize)
                val chunks = TestProtocol.encodeChunkedMessage(
                    sessionId = sessionId,
                    sequenceNumber = seq,
                    messageId = msgId,
                    payloadBytes = payload,
                    chunkPayloadSize = validChunkSize
                )
                mutableRecords.add(
                    MutableRecord(
                        sequenceNumber = seq,
                        messageId = msgId,
                        payloadBytes = payload,
                        chunks = chunks
                    )
                )
            }
            publishSnapshotLocked()
        }

        executor.execute {
            runSession(sessionId, normalizedConfig)
        }
        return true
    }

    fun stopTest() {
        synchronized(stateLock) {
            if (!isRunning) return
            stopRequested = true
            statusMessage = "Stopping test..."
            stateLock.notifyAll()
            publishSnapshotLocked()
        }
    }

    fun resetResults() {
        synchronized(stateLock) {
            if (isRunning) return
            activeSessionId = ""
            activeTimestampIso = ""
            recordedTotalDurationMs = 0L
            batteryBefore = null
            batteryAfter = null
            disconnectionsDuringTest = 0
            statusMessage = "Ready"
            mutableRecords.clear()
            publishSnapshotLocked()
        }
    }

    fun updateMaxVerifiedDistance(distance: String) {
        synchronized(stateLock) {
            activeConfig = activeConfig.copy(maxVerifiedDistanceMetres = distance)
            publishSnapshotLocked()
        }
    }

    fun onChunkAckReceived(ack: TestProtocol.ChunkAck) {
        synchronized(stateLock) {
            if (!isRunning || ack.sessionId != activeSessionId) return
            val index = ack.sequenceNumber - 1
            if (index !in mutableRecords.indices) return
            val record = mutableRecords[index]

            if (record.messageId != ack.messageId) return
            // Ignore duplicate ACKs and ACKs arriving after final timeout or send failure.
            if (record.sendStatus != SendStatus.SENT || record.ackStatus != AckStatus.PENDING) {
                return
            }

            val sentAt = record.lastAttemptSentNanoTime ?: return
            val now = nanoTimeProvider()
            record.duplicateChunks += ack.duplicateChunks
            record.outOfOrderChunks += ack.outOfOrderChunks
            record.missingChunks = ack.missingChunks
            record.reassemblyNanos = ack.reassemblyNanos
            record.checksumValid = ack.checksumValid

            if (ack.checksumValid) {
                record.ackStatus = AckStatus.ACKED
                record.reconstructed = true
                record.rttNanos = (now - sentAt).coerceAtLeast(0L)
            } else {
                record.ackStatus = AckStatus.FAILED
                record.reconstructed = false
            }
            stateLock.notifyAll()
            publishSnapshotLocked()
        }
    }

    fun onAckReceived(ack: TestProtocol.ParsedAck) {
        onChunkAckReceived(
            TestProtocol.ChunkAck(
                sessionId = ack.sessionId,
                sequenceNumber = ack.sequenceNumber,
                messageId = ack.messageId,
                checksumValid = true,
                receivedChunks = 1,
                duplicateChunks = 0,
                outOfOrderChunks = 0,
                missingChunks = 0,
                reassemblyNanos = 0L
            )
        )
    }

    fun onConnectionLost() {
        synchronized(stateLock) {
            if (!isRunning) return
            disconnectionsDuringTest++
            disconnectAborted = true
            stopRequested = true
            for (record in mutableRecords) {
                if (record.sendStatus == SendStatus.SENT && record.ackStatus == AckStatus.PENDING) {
                    record.ackStatus = AckStatus.FAILED
                    record.missingChunks = record.chunks.size
                } else if (record.sendStatus == SendStatus.PENDING) {
                    record.sendStatus = SendStatus.CANCELLED
                    record.ackStatus = AckStatus.CANCELLED
                }
            }
            statusMessage = "Test stopped: Bluetooth disconnected"
            stateLock.notifyAll()
            publishSnapshotLocked()
        }
    }

    fun buildCsvExport(): String {
        val snapshot = getSnapshot()
        return TestLabCsvExporter.formatCsv(
            timestampIso = snapshot.timestampIso,
            sessionId = snapshot.sessionId.ifBlank { "none" },
            transportMode = snapshot.transportMode.displayName,
            deviceModel = snapshot.deviceModel,
            androidVersion = snapshot.androidVersion,
            localDeviceName = snapshot.localDeviceName,
            remoteDeviceName = snapshot.remoteDeviceName,
            distanceMetres = snapshot.distanceMetres,
            maxVerifiedDistanceMetres = snapshot.maxVerifiedDistanceMetres,
            configuredPayloadSizeBytes = snapshot.configuredSizeBytes,
            chunkPayloadSizeBytes = snapshot.chunkPayloadSizeBytes,
            negotiatedMtu = snapshot.negotiatedMtu,
            messageCount = snapshot.configuredCount,
            delayMs = snapshot.delayMs,
            totalDurationMs = snapshot.totalDurationMs,
            connectionAttempts = snapshot.connectionAttempts,
            successfulConnections = snapshot.successfulConnections,
            disconnectionsDuringTest = snapshot.disconnectionsDuringTest,
            rssiDbm = snapshot.rssiDbm,
            batteryBefore = snapshot.batteryBefore,
            batteryAfter = snapshot.batteryAfter,
            records = snapshot.records,
            stats = snapshot.stats
        )
    }

    fun shutdown() {
        stopTest()
        executor.shutdown()
    }

    private fun runSession(sessionId: String, config: TestLabConfig) {
        val timeoutNanos = config.ackTimeoutMs * 1_000_000L

        for (seq in 1..config.messageCount) {
            synchronized(stateLock) {
                if (!isRunning || activeSessionId != sessionId || stopRequested) {
                    finalizeStoppedRecordsLocked()
                    finishSessionLocked()
                    return
                }
            }

            if (!transport.isConnected()) {
                onConnectionLost()
                synchronized(stateLock) {
                    finishSessionLocked()
                }
                return
            }

            val transmitted = transmitMessageChunks(sessionId, seq - 1, isRetransmission = false)
            if (!transmitted) {
                synchronized(stateLock) {
                    if (activeSessionId == sessionId && !transport.isConnected()) {
                        disconnectionsDuringTest++
                        disconnectAborted = true
                        stopRequested = true
                        finalizeStoppedRecordsLocked()
                        finishSessionLocked()
                        return
                    }
                }
            }

            // Process any timed-out messages eligible for retry before delaying.
            processPendingRetriesAndTimeouts(sessionId, config.maxRetries, timeoutNanos)

            if (seq < config.messageCount && config.delayMs > 0L) {
                synchronized(stateLock) {
                    if (!stopRequested && !disconnectAborted) {
                        try {
                            stateLock.wait(config.delayMs)
                        } catch (_: InterruptedException) {
                            stopRequested = true
                        }
                    }
                }
            }
        }

        // Wait for remaining in-flight ACKs, performing retries upon timeout until resolved.
        while (true) {
            processPendingRetriesAndTimeouts(sessionId, config.maxRetries, timeoutNanos)

            synchronized(stateLock) {
                if (activeSessionId != sessionId) return
                val now = nanoTimeProvider()

                if (stopRequested || disconnectAborted || !transport.isConnected()) {
                    if (!transport.isConnected()) {
                        disconnectionsDuringTest++
                        disconnectAborted = true
                    }
                    finalizeStoppedRecordsLocked()
                    finishSessionLocked()
                    return
                }

                val nextWaitMs = computeNextTimeoutWaitMsLocked(now, timeoutNanos)
                if (nextWaitMs == null) {
                    statusMessage = "Test completed (${config.messageCount} messages)"
                    finishSessionLocked()
                    return
                }

                publishSnapshotLocked()
                if (nextWaitMs > 0L) {
                    try {
                        stateLock.wait(nextWaitMs)
                    } catch (_: InterruptedException) {
                        stopRequested = true
                    }
                }
            }
        }
    }

    private fun transmitMessageChunks(
        sessionId: String,
        recordIndex: Int,
        isRetransmission: Boolean
    ): Boolean {
        val chunks: List<TestProtocol.EncodedChunk>
        synchronized(stateLock) {
            if (!isRunning || activeSessionId != sessionId || stopRequested) return false
            val record = mutableRecords[recordIndex]
            chunks = record.chunks
            record.attempts++
            record.lastAttemptSentNanoTime = nanoTimeProvider()
            record.sendStatus = SendStatus.SENT
            statusMessage = if (isRetransmission) {
                "Retransmitting msg #${record.sequenceNumber} (attempt ${record.attempts})..."
            } else {
                "Sending ${record.sequenceNumber}/${mutableRecords.size}..."
            }
            publishSnapshotLocked()
        }

        val txStart = nanoTimeProvider()
        var allChunksSent = true
        for (chunk in chunks) {
            synchronized(stateLock) {
                if (!isRunning || activeSessionId != sessionId || stopRequested) {
                    allChunksSent = false
                }
            }
            if (!allChunksSent) break
            if (!transport.sendProtocolLineSync(chunk.wireLine)) {
                allChunksSent = false
                break
            }
        }
        val txEnd = nanoTimeProvider()

        synchronized(stateLock) {
            if (activeSessionId != sessionId) return false
            val record = mutableRecords[recordIndex]
            record.chunkTxNanos += (txEnd - txStart).coerceAtLeast(0L)
            record.hasChunkTxTiming = true
            if (!allChunksSent) {
                record.sendStatus = SendStatus.SEND_FAILED
                record.ackStatus = AckStatus.FAILED
                record.missingChunks = record.chunks.size
            }
            publishSnapshotLocked()
        }
        return allChunksSent
    }

    private fun processPendingRetriesAndTimeouts(
        sessionId: String,
        maxRetries: Int,
        timeoutNanos: Long
    ) {
        val retryIndices = mutableListOf<Int>()
        synchronized(stateLock) {
            if (activeSessionId != sessionId) return
            val now = nanoTimeProvider()
            for (i in mutableRecords.indices) {
                val record = mutableRecords[i]
                if (record.sendStatus == SendStatus.SENT && record.ackStatus == AckStatus.PENDING) {
                    val sentAt = record.lastAttemptSentNanoTime ?: continue
                    if (now - sentAt >= timeoutNanos) {
                        if (record.attempts <= maxRetries && !stopRequested && !disconnectAborted) {
                            retryIndices.add(i)
                        } else {
                            record.ackStatus = AckStatus.TIMEOUT
                            record.missingChunks = record.chunks.size
                        }
                    }
                }
            }
            if (retryIndices.isEmpty()) {
                publishSnapshotLocked()
            }
        }

        for (index in retryIndices) {
            if (!transport.isConnected()) break
            transmitMessageChunks(sessionId, index, isRetransmission = true)
        }
    }

    private fun computeNextTimeoutWaitMsLocked(nowNanos: Long, timeoutNanos: Long): Long? {
        var earliestRemainingNanos: Long? = null
        for (record in mutableRecords) {
            if (record.sendStatus == SendStatus.SENT && record.ackStatus == AckStatus.PENDING) {
                val sentAt = record.lastAttemptSentNanoTime ?: continue
                val remaining = (sentAt + timeoutNanos) - nowNanos
                if (remaining <= 0L) {
                    return 0L
                }
                if (earliestRemainingNanos == null || remaining < earliestRemainingNanos) {
                    earliestRemainingNanos = remaining
                }
            }
        }
        return earliestRemainingNanos?.let { ((it + 999_999L) / 1_000_000L).coerceAtLeast(1L) }
    }

    private fun finalizeStoppedRecordsLocked() {
        for (record in mutableRecords) {
            if (record.sendStatus == SendStatus.PENDING) {
                record.sendStatus = SendStatus.CANCELLED
                record.ackStatus = AckStatus.CANCELLED
            } else if (record.sendStatus == SendStatus.SENT && record.ackStatus == AckStatus.PENDING) {
                record.ackStatus = if (disconnectAborted) AckStatus.FAILED else AckStatus.CANCELLED
            }
        }
        statusMessage = if (disconnectAborted) {
            "Test stopped: Bluetooth disconnected"
        } else {
            "Test stopped"
        }
    }

    private fun finishSessionLocked() {
        isRunning = false
        recordedTotalDurationMs = ((nanoTimeProvider() - testStartNanos).coerceAtLeast(0L)) / 1_000_000L
        batteryAfter = batterySampler()
        activeNegotiatedMtu = transport.getNegotiatedMtu() ?: activeNegotiatedMtu
        activeRssiDbm = transport.getLastRssiDbm() ?: activeRssiDbm
        stateLock.notifyAll()
        publishSnapshotLocked()
    }

    private fun publishSnapshotLocked() {
        val immutableRecords = mutableRecords.map { it.toImmutable() }
        val stats = TestStatisticsCalculator.compute(immutableRecords)
        val liveDurationMs = if (isRunning && testStartNanos > 0L) {
            ((nanoTimeProvider() - testStartNanos).coerceAtLeast(0L)) / 1_000_000L
        } else {
            recordedTotalDurationMs
        }
        val snapshot = TestLabSnapshot(
            isRunning = isRunning,
            sessionId = activeSessionId,
            timestampIso = activeTimestampIso,
            transportMode = if (activeSessionId.isNotBlank()) activeTransportMode else transport.getTransportMode(),
            statusMessage = statusMessage,
            localDeviceName = localName,
            remoteDeviceName = remoteName,
            deviceModel = deviceModel,
            androidVersion = androidVersion,
            configuredCount = activeConfig.messageCount,
            configuredSizeBytes = activeConfig.messageSizeBytes,
            chunkPayloadSizeBytes = activeConfig.chunkPayloadSizeBytes,
            negotiatedMtu = if (activeSessionId.isNotBlank()) activeNegotiatedMtu else transport.getNegotiatedMtu(),
            rssiDbm = if (activeSessionId.isNotBlank()) activeRssiDbm else transport.getLastRssiDbm(),
            distanceMetres = activeConfig.distanceMetres,
            maxVerifiedDistanceMetres = activeConfig.maxVerifiedDistanceMetres,
            delayMs = activeConfig.delayMs,
            totalDurationMs = liveDurationMs,
            connectionAttempts = connectionAttempts,
            successfulConnections = successfulConnections,
            disconnectionsDuringTest = disconnectionsDuringTest,
            batteryBefore = batteryBefore,
            batteryAfter = batteryAfter,
            records = immutableRecords,
            stats = stats
        )
        latestSnapshot.set(snapshot)
        scheduleUiEmit()
    }

    private fun scheduleUiEmit() {
        if (uiUpdatePending.compareAndSet(false, true)) {
            dispatchToUi {
                uiUpdatePending.set(false)
                onSnapshotChanged(latestSnapshot.get())
            }
        }
    }
}
