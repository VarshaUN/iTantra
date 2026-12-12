package com.itantra.transceiver

import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class TestLabConfig(
    val messageCount: Int = 100,
    val messageSizeBytes: Int = 100,
    val distanceMetres: String = "1.0",
    val delayMs: Long = 50L,
    val ackTimeoutMs: Long = 3000L
)

data class TestLabSnapshot(
    val isRunning: Boolean = false,
    val sessionId: String = "",
    val transportMode: TransportMode = TransportMode.RFCOMM,
    val statusMessage: String = "Ready",
    val localDeviceName: String = "This Phone",
    val remoteDeviceName: String = "Unknown",
    val configuredCount: Int = 100,
    val configuredSizeBytes: Int = 100,
    val actualSizeBytes: Int = 100,
    val distanceMetres: String = "1.0",
    val delayMs: Long = 50L,
    val records: List<TestMessageRecord> = emptyList(),
    val stats: TestSummaryStats = TestStatisticsCalculator.compute(emptyList())
)

/**
 * Thread-safe controller for executing RFCOMM performance tests, tracking RTT via a monotonic
 * nanosecond clock, deduplicating ACKs, and publishing immutable snapshots to the UI.
 */
class TestLabController(
    private val transport: Transport,
    private val nanoTimeProvider: () -> Long,
    private val dispatchToUi: (() -> Unit) -> Unit,
    private val onSnapshotChanged: (TestLabSnapshot) -> Unit
) {

    interface Transport {
        fun getTransportMode(): TransportMode
        fun isConnected(): Boolean
        fun getLocalDeviceName(): String
        fun getRemoteDeviceName(): String
        fun sendProtocolLineSync(wireLine: String): Boolean
    }

    private data class MutableRecord(
        val sequenceNumber: Int,
        val messageId: String,
        var byteSize: Int = 0,
        var sendStatus: SendStatus = SendStatus.PENDING,
        var ackStatus: AckStatus = AckStatus.PENDING,
        var sentNanoTime: Long? = null,
        var rttNanos: Long? = null
    ) {
        fun toImmutable(): TestMessageRecord {
            return TestMessageRecord(
                sequenceNumber = sequenceNumber,
                messageId = messageId,
                byteSize = byteSize,
                sendStatus = sendStatus,
                ackStatus = ackStatus,
                rttNanos = rttNanos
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
    private var activeTransportMode = TransportMode.RFCOMM
    private var activeConfig = TestLabConfig()
    private var localName = "This Phone"
    private var remoteName = "Unknown"
    private var actualByteSize = 0
    private var statusMessage = "Ready"
    private val mutableRecords = mutableListOf<MutableRecord>()

    fun getSnapshot(): TestLabSnapshot = latestSnapshot.get()

    fun startTest(config: TestLabConfig): Boolean {
        val validCount = config.messageCount.coerceAtLeast(1)
        val validSize = config.messageSizeBytes.coerceAtLeast(1)
        val validDelay = config.delayMs.coerceAtLeast(0L)
        val validTimeout = config.ackTimeoutMs.coerceAtLeast(200L)
        val normalizedConfig = config.copy(
            messageCount = validCount,
            messageSizeBytes = validSize,
            delayMs = validDelay,
            ackTimeoutMs = validTimeout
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
            activeTransportMode = transport.getTransportMode()
            activeConfig = normalizedConfig
            localName = transport.getLocalDeviceName()
            remoteName = transport.getRemoteDeviceName()
            actualByteSize = TestProtocol.encodeTestMessage(
                sessionId = sessionId,
                sequenceNumber = 1,
                messageId = "$sessionId-1",
                targetSizeBytes = validSize
            ).actualByteSize
            statusMessage = "Running session $sessionId (0/$validCount)..."

            mutableRecords.clear()
            for (seq in 1..validCount) {
                mutableRecords.add(
                    MutableRecord(
                        sequenceNumber = seq,
                        messageId = "$sessionId-$seq",
                        byteSize = actualByteSize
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
            actualByteSize = 0
            statusMessage = "Ready"
            mutableRecords.clear()
            publishSnapshotLocked()
        }
    }

    fun onAckReceived(ack: TestProtocol.ParsedAck) {
        var matched = false
        synchronized(stateLock) {
            if (!isRunning || ack.sessionId != activeSessionId) return
            val index = ack.sequenceNumber - 1
            if (index !in mutableRecords.indices) return
            val record = mutableRecords[index]

            if (record.messageId != ack.messageId) return
            // Ignore duplicate ACKs and ACKs arriving after timeout or send failure.
            if (record.sendStatus != SendStatus.SENT || record.ackStatus != AckStatus.PENDING) {
                return
            }

            val sentAt = record.sentNanoTime ?: return
            val now = nanoTimeProvider()
            record.ackStatus = AckStatus.ACKED
            record.rttNanos = (now - sentAt).coerceAtLeast(0L)
            matched = true
            stateLock.notifyAll()
            publishSnapshotLocked()
        }
        if (matched) {
            scheduleUiEmit()
        }
    }

    fun onConnectionLost() {
        synchronized(stateLock) {
            if (!isRunning) return
            disconnectAborted = true
            stopRequested = true
            for (record in mutableRecords) {
                if (record.sendStatus == SendStatus.SENT && record.ackStatus == AckStatus.PENDING) {
                    record.ackStatus = AckStatus.FAILED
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
            sessionId = snapshot.sessionId.ifBlank { "none" },
            transportMode = snapshot.transportMode.displayName,
            localDeviceName = snapshot.localDeviceName,
            remoteDeviceName = snapshot.remoteDeviceName,
            configuredMessageSizeBytes = snapshot.configuredSizeBytes,
            actualMessageSizeBytes = snapshot.actualSizeBytes,
            distanceMetres = snapshot.distanceMetres,
            delayMs = snapshot.delayMs,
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

            val encoded = TestProtocol.encodeTestMessage(
                sessionId = sessionId,
                sequenceNumber = seq,
                messageId = "$sessionId-$seq",
                targetSizeBytes = config.messageSizeBytes
            )

            // Store send timestamp before writing so immediate ACKs find sentNanoTime ready.
            synchronized(stateLock) {
                if (!isRunning || activeSessionId != sessionId || stopRequested) {
                    finalizeStoppedRecordsLocked()
                    finishSessionLocked()
                    return
                }
                val record = mutableRecords[seq - 1]
                record.byteSize = encoded.actualByteSize
                record.sentNanoTime = nanoTimeProvider()
                record.sendStatus = SendStatus.SENT
                actualByteSize = encoded.actualByteSize
                statusMessage = "Sending $seq/${config.messageCount}..."
                expireTimedOutRecordsLocked(nanoTimeProvider(), timeoutNanos)
                publishSnapshotLocked()
            }

            val sentOk = transport.sendProtocolLineSync(encoded.wireLine)

            synchronized(stateLock) {
                if (activeSessionId != sessionId) return
                val record = mutableRecords[seq - 1]
                if (!sentOk) {
                    record.sendStatus = SendStatus.SEND_FAILED
                    record.ackStatus = AckStatus.FAILED
                    if (!transport.isConnected()) {
                        disconnectAborted = true
                        stopRequested = true
                    }
                }
                publishSnapshotLocked()
            }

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

        // Wait for remaining in-flight ACKs up to their per-message deadlines.
        while (true) {
            synchronized(stateLock) {
                if (activeSessionId != sessionId) return
                val now = nanoTimeProvider()
                expireTimedOutRecordsLocked(now, timeoutNanos)

                if (stopRequested || disconnectAborted || !transport.isConnected()) {
                    if (!transport.isConnected()) {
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

    private fun expireTimedOutRecordsLocked(nowNanos: Long, timeoutNanos: Long) {
        for (record in mutableRecords) {
            if (record.sendStatus == SendStatus.SENT && record.ackStatus == AckStatus.PENDING) {
                val sentAt = record.sentNanoTime ?: continue
                if (nowNanos - sentAt >= timeoutNanos) {
                    record.ackStatus = AckStatus.TIMEOUT
                }
            }
        }
    }

    private fun computeNextTimeoutWaitMsLocked(nowNanos: Long, timeoutNanos: Long): Long? {
        var earliestRemainingNanos: Long? = null
        for (record in mutableRecords) {
            if (record.sendStatus == SendStatus.SENT && record.ackStatus == AckStatus.PENDING) {
                val sentAt = record.sentNanoTime ?: continue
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
        stateLock.notifyAll()
        publishSnapshotLocked()
    }

    private fun publishSnapshotLocked() {
        val immutableRecords = mutableRecords.map { it.toImmutable() }
        val stats = TestStatisticsCalculator.compute(immutableRecords)
        val snapshot = TestLabSnapshot(
            isRunning = isRunning,
            sessionId = activeSessionId,
            transportMode = if (activeSessionId.isNotBlank()) activeTransportMode else transport.getTransportMode(),
            statusMessage = statusMessage,
            localDeviceName = localName,
            remoteDeviceName = remoteName,
            configuredCount = activeConfig.messageCount,
            configuredSizeBytes = activeConfig.messageSizeBytes,
            actualSizeBytes = actualByteSize,
            distanceMetres = activeConfig.distanceMetres,
            delayMs = activeConfig.delayMs,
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
