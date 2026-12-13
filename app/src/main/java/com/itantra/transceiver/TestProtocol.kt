package com.itantra.transceiver

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.CRC32
import kotlin.math.roundToInt

/**
 * Dedicated line protocol for Bluetooth Test Lab packets, chunked payloads, and ACKs.
 * Uses an STX control prefix (\u0002) so test traffic never collides with user-typed chat text.
 */
object TestProtocol {

    private const val CONTROL_PREFIX = "\u0002ITANTRA:"
    private const val TEST_TAG = "${CONTROL_PREFIX}T|"
    private const val ACK_TAG = "${CONTROL_PREFIX}A|"
    private const val CHUNK_TAG = "${CONTROL_PREFIX}C|"
    private const val CHUNK_ACK_TAG = "${CONTROL_PREFIX}K|"
    private const val FIELD_SEPARATOR = "|"

    data class EncodedTestFrame(
        val wireLine: String,
        val actualByteSize: Int
    )

    data class ParsedTestMessage(
        val sessionId: String,
        val sequenceNumber: Int,
        val messageId: String,
        val declaredPayloadBytes: Int
    )

    data class ParsedAck(
        val sessionId: String,
        val sequenceNumber: Int,
        val messageId: String
    )

    data class ChunkFrame(
        val sessionId: String,
        val sequenceNumber: Int,
        val messageId: String,
        val chunkIndex: Int,
        val totalChunks: Int,
        val totalMessageBytes: Int,
        val expectedCrc32Hex: String,
        val declaredPayloadBytes: Int,
        val data: String
    )

    data class EncodedChunk(
        val chunkIndex: Int,
        val payloadBytes: Int,
        val wireLine: String
    )

    data class ChunkAck(
        val sessionId: String,
        val sequenceNumber: Int,
        val messageId: String,
        val checksumValid: Boolean,
        val receivedChunks: Int,
        val duplicateChunks: Int,
        val outOfOrderChunks: Int,
        val missingChunks: Int,
        val reassemblyNanos: Long
    )

    fun isProtocolFrame(line: String): Boolean = line.startsWith(CONTROL_PREFIX)

    fun computeCrc32Hex(bytes: ByteArray): String {
        val crc = CRC32()
        crc.update(bytes)
        return String.format(Locale.US, "%08x", crc.value)
    }

    /**
     * Generates a deterministic ASCII payload of exact [sizeBytes] containing the [messageId]
     * prefix and repeating hexadecimal pattern so the receiver can verify exact content via CRC32.
     */
    fun generateDeterministicPayload(messageId: String, sizeBytes: Int): ByteArray {
        val target = sizeBytes.coerceAtLeast(1)
        val safeId = sanitizeField(messageId)
        val seed = "ITANTRA:$safeId:"
        val pattern = "0123456789ABCDEF"
        val sb = StringBuilder(target)
        sb.append(seed)
        var idx = 0
        while (sb.length < target) {
            sb.append(pattern[idx % pattern.length])
            idx++
        }
        return sb.substring(0, target).toByteArray(StandardCharsets.UTF_8)
    }

    fun encodeChunkedMessage(
        sessionId: String,
        sequenceNumber: Int,
        messageId: String,
        payloadBytes: ByteArray,
        chunkPayloadSize: Int
    ): List<EncodedChunk> {
        val safeSession = sanitizeField(sessionId)
        val safeMsgId = sanitizeField(messageId)
        val safeChunkSize = chunkPayloadSize.coerceAtLeast(1)
        val crcHex = computeCrc32Hex(payloadBytes)
        val totalChunks = ((payloadBytes.size + safeChunkSize - 1) / safeChunkSize).coerceAtLeast(1)
        val chunks = ArrayList<EncodedChunk>(totalChunks)

        for (chunkIndex in 0 until totalChunks) {
            val start = chunkIndex * safeChunkSize
            val end = (start + safeChunkSize).coerceAtMost(payloadBytes.size)
            val slice = payloadBytes.copyOfRange(start, end)
            val dataStr = String(slice, StandardCharsets.UTF_8)
            val wireLine = "$CHUNK_TAG$safeSession|$sequenceNumber|$safeMsgId|" +
                "$chunkIndex|$totalChunks|${payloadBytes.size}|$crcHex|${slice.size}|$dataStr"
            chunks.add(
                EncodedChunk(
                    chunkIndex = chunkIndex,
                    payloadBytes = slice.size,
                    wireLine = wireLine
                )
            )
        }
        return chunks
    }

    fun parseChunkFrame(line: String): ChunkFrame? {
        if (!line.startsWith(CHUNK_TAG)) return null
        val body = line.removePrefix(CHUNK_TAG)
        val parts = body.split(FIELD_SEPARATOR, limit = 9)
        if (parts.size != 9) return null

        val sessionId = parts[0]
        val seq = parts[1].toIntOrNull() ?: return null
        val messageId = parts[2]
        val chunkIndex = parts[3].toIntOrNull() ?: return null
        val totalChunks = parts[4].toIntOrNull() ?: return null
        val totalMsgBytes = parts[5].toIntOrNull() ?: return null
        val crcHex = parts[6]
        val declaredLen = parts[7].toIntOrNull() ?: return null
        val data = parts[8]

        if (sessionId.isBlank() || seq <= 0 || messageId.isBlank()) return null
        if (totalChunks <= 0 || chunkIndex !in 0 until totalChunks) return null
        if (totalMsgBytes <= 0 || declaredLen < 0 || crcHex.length != 8) return null

        val actualLen = data.toByteArray(StandardCharsets.UTF_8).size
        if (actualLen != declaredLen) return null

        return ChunkFrame(
            sessionId = sessionId,
            sequenceNumber = seq,
            messageId = messageId,
            chunkIndex = chunkIndex,
            totalChunks = totalChunks,
            totalMessageBytes = totalMsgBytes,
            expectedCrc32Hex = crcHex,
            declaredPayloadBytes = declaredLen,
            data = data
        )
    }

    fun encodeChunkAck(ack: ChunkAck): String {
        val statusTag = if (ack.checksumValid) "OK" else "CRC_FAIL"
        return "$CHUNK_ACK_TAG${sanitizeField(ack.sessionId)}|${ack.sequenceNumber}|" +
            "${sanitizeField(ack.messageId)}|$statusTag|${ack.receivedChunks}|" +
            "${ack.duplicateChunks}|${ack.outOfOrderChunks}|${ack.missingChunks}|${ack.reassemblyNanos}"
    }

    fun parseChunkAck(line: String): ChunkAck? {
        if (!line.startsWith(CHUNK_ACK_TAG)) return null
        val body = line.removePrefix(CHUNK_ACK_TAG)
        val parts = body.split(FIELD_SEPARATOR)
        if (parts.size != 9) return null

        val sessionId = parts[0]
        val seq = parts[1].toIntOrNull() ?: return null
        val messageId = parts[2]
        val status = parts[3]
        val receivedChunks = parts[4].toIntOrNull() ?: return null
        val duplicateChunks = parts[5].toIntOrNull() ?: return null
        val outOfOrderChunks = parts[6].toIntOrNull() ?: return null
        val missingChunks = parts[7].toIntOrNull() ?: return null
        val reassemblyNanos = parts[8].toLongOrNull() ?: return null

        if (sessionId.isBlank() || seq <= 0 || messageId.isBlank()) return null
        if (status != "OK" && status != "CRC_FAIL") return null
        if (receivedChunks < 0 || duplicateChunks < 0 || outOfOrderChunks < 0 ||
            missingChunks < 0 || reassemblyNanos < 0L
        ) {
            return null
        }

        return ChunkAck(
            sessionId = sessionId,
            sequenceNumber = seq,
            messageId = messageId,
            checksumValid = status == "OK",
            receivedChunks = receivedChunks,
            duplicateChunks = duplicateChunks,
            outOfOrderChunks = outOfOrderChunks,
            missingChunks = missingChunks,
            reassemblyNanos = reassemblyNanos
        )
    }

    /**
     * Builds a legacy single-frame test message padded with ASCII 'x'. Preserved for backwards compatibility.
     */
    fun encodeTestMessage(
        sessionId: String,
        sequenceNumber: Int,
        messageId: String,
        targetSizeBytes: Int
    ): EncodedTestFrame {
        val safeSession = sanitizeField(sessionId)
        val safeMsgId = sanitizeField(messageId)
        val requested = targetSizeBytes.coerceAtLeast(1)

        var payloadLength = 0
        repeat(2) {
            val header = "$TEST_TAG$safeSession|$sequenceNumber|$safeMsgId|$payloadLength|"
            val headerBytes = header.toByteArray(StandardCharsets.UTF_8).size
            payloadLength = (requested - headerBytes).coerceAtLeast(0)
        }

        val finalHeader = "$TEST_TAG$safeSession|$sequenceNumber|$safeMsgId|$payloadLength|"
        val padding = "x".repeat(payloadLength)
        val wireLine = finalHeader + padding
        val actualBytes = wireLine.toByteArray(StandardCharsets.UTF_8).size
        return EncodedTestFrame(wireLine = wireLine, actualByteSize = actualBytes)
    }

    fun parseTestMessage(line: String): ParsedTestMessage? {
        if (!line.startsWith(TEST_TAG)) return null
        val body = line.removePrefix(TEST_TAG)
        val parts = body.split(FIELD_SEPARATOR, limit = 5)
        if (parts.size != 5) return null

        val sessionId = parts[0]
        val sequenceNumber = parts[1].toIntOrNull() ?: return null
        val messageId = parts[2]
        val declaredPayloadBytes = parts[3].toIntOrNull() ?: return null
        val payload = parts[4]

        if (sessionId.isBlank() || sequenceNumber <= 0 || messageId.isBlank() || declaredPayloadBytes < 0) {
            return null
        }

        val actualPayloadBytes = payload.toByteArray(StandardCharsets.UTF_8).size
        if (actualPayloadBytes != declaredPayloadBytes) {
            return null
        }

        return ParsedTestMessage(
            sessionId = sessionId,
            sequenceNumber = sequenceNumber,
            messageId = messageId,
            declaredPayloadBytes = declaredPayloadBytes
        )
    }

    fun encodeAck(sessionId: String, sequenceNumber: Int, messageId: String): String {
        return "$ACK_TAG${sanitizeField(sessionId)}|$sequenceNumber|${sanitizeField(messageId)}"
    }

    fun parseAck(line: String): ParsedAck? {
        if (!line.startsWith(ACK_TAG)) return null
        val body = line.removePrefix(ACK_TAG)
        val parts = body.split(FIELD_SEPARATOR)
        if (parts.size != 3) return null

        val sessionId = parts[0]
        val sequenceNumber = parts[1].toIntOrNull() ?: return null
        val messageId = parts[2]

        if (sessionId.isBlank() || sequenceNumber <= 0 || messageId.isBlank()) {
            return null
        }

        return ParsedAck(
            sessionId = sessionId,
            sequenceNumber = sequenceNumber,
            messageId = messageId
        )
    }

    private fun sanitizeField(value: String): String {
        return value.replace(FIELD_SEPARATOR, "_").replace("\r", "").replace("\n", "")
    }
}

/**
 * Reassembles chunked frames across multiple simultaneous message IDs, detecting missing,
 * duplicate, and out-of-order chunks and verifying reconstructed length and CRC32.
 */
class ChunkReassemblerEngine(
    private val nanoTimeProvider: () -> Long,
    private val incompleteTimeoutNanos: Long = 5_000_000_000L
) {
    sealed class ProcessResult {
        data object Buffered : ProcessResult()
        data object IgnoredInvalid : ProcessResult()
        data class Completed(
            val messageId: String,
            val sequenceNumber: Int,
            val reconstructedBytes: ByteArray,
            val checksumValid: Boolean,
            val ack: TestProtocol.ChunkAck
        ) : ProcessResult()
    }

    data class ExpiredMessage(
        val messageId: String,
        val sequenceNumber: Int,
        val totalChunks: Int,
        val receivedChunks: Int,
        val missingChunks: Int,
        val duplicateChunks: Int,
        val outOfOrderChunks: Int
    )

    private class InFlightEntry(
        val sessionId: String,
        val sequenceNumber: Int,
        val messageId: String,
        val totalChunks: Int,
        val totalMessageBytes: Int,
        val expectedCrc32Hex: String,
        val startNanoTime: Long
    ) {
        var lastUpdateNanoTime: Long = startNanoTime
        val chunks: Array<ByteArray?> = arrayOfNulls(totalChunks)
        var uniqueReceived: Int = 0
        var nextContiguousIndex: Int = 0
        var duplicateCount: Int = 0
        var outOfOrderCount: Int = 0
    }

    private val lock = Any()
    private val inFlight = LinkedHashMap<String, InFlightEntry>()
    private val completedHistory = LinkedHashMap<String, TestProtocol.ChunkAck>()

    fun onChunkReceived(frame: TestProtocol.ChunkFrame): ProcessResult {
        val now = nanoTimeProvider()
        val dataBytes = frame.data.toByteArray(StandardCharsets.UTF_8)
        if (dataBytes.size != frame.declaredPayloadBytes) {
            return ProcessResult.IgnoredInvalid
        }

        synchronized(lock) {
            // Handle retransmissions of an already-completed messageId cleanly.
            val previousAck = completedHistory[frame.messageId]
            if (previousAck != null && previousAck.sessionId == frame.sessionId) {
                val updated = previousAck.copy(duplicateChunks = previousAck.duplicateChunks + 1)
                completedHistory[frame.messageId] = updated
                return ProcessResult.Completed(
                    messageId = frame.messageId,
                    sequenceNumber = frame.sequenceNumber,
                    reconstructedBytes = ByteArray(0),
                    checksumValid = updated.checksumValid,
                    ack = updated
                )
            }

            val entry = inFlight.getOrPut(frame.messageId) {
                InFlightEntry(
                    sessionId = frame.sessionId,
                    sequenceNumber = frame.sequenceNumber,
                    messageId = frame.messageId,
                    totalChunks = frame.totalChunks,
                    totalMessageBytes = frame.totalMessageBytes,
                    expectedCrc32Hex = frame.expectedCrc32Hex,
                    startNanoTime = now
                )
            }

            if (entry.sessionId != frame.sessionId ||
                entry.totalChunks != frame.totalChunks ||
                entry.totalMessageBytes != frame.totalMessageBytes ||
                entry.expectedCrc32Hex != frame.expectedCrc32Hex
            ) {
                return ProcessResult.IgnoredInvalid
            }

            entry.lastUpdateNanoTime = now

            if (entry.chunks[frame.chunkIndex] != null) {
                entry.duplicateCount++
                return ProcessResult.Buffered
            }

            if (frame.chunkIndex != entry.nextContiguousIndex) {
                entry.outOfOrderCount++
            }

            entry.chunks[frame.chunkIndex] = dataBytes
            entry.uniqueReceived++
            while (entry.nextContiguousIndex < entry.totalChunks &&
                entry.chunks[entry.nextContiguousIndex] != null
            ) {
                entry.nextContiguousIndex++
            }

            if (entry.uniqueReceived < entry.totalChunks) {
                return ProcessResult.Buffered
            }

            inFlight.remove(frame.messageId)
            val reassembled = ByteArrayOutputStream(entry.totalMessageBytes)
            for (part in entry.chunks) {
                reassembled.write(part ?: ByteArray(0))
            }
            val fullBytes = reassembled.toByteArray()
            val lengthValid = fullBytes.size == entry.totalMessageBytes
            val crcValid = lengthValid &&
                TestProtocol.computeCrc32Hex(fullBytes)
                    .equals(entry.expectedCrc32Hex, ignoreCase = true)

            val reassemblyNanos = (now - entry.startNanoTime).coerceAtLeast(0L)
            val ack = TestProtocol.ChunkAck(
                sessionId = entry.sessionId,
                sequenceNumber = entry.sequenceNumber,
                messageId = entry.messageId,
                checksumValid = crcValid,
                receivedChunks = entry.uniqueReceived,
                duplicateChunks = entry.duplicateCount,
                outOfOrderChunks = entry.outOfOrderCount,
                missingChunks = 0,
                reassemblyNanos = reassemblyNanos
            )
            rememberCompletedLocked(frame.messageId, ack)

            return ProcessResult.Completed(
                messageId = entry.messageId,
                sequenceNumber = entry.sequenceNumber,
                reconstructedBytes = fullBytes,
                checksumValid = crcValid,
                ack = ack
            )
        }
    }

    fun expireIncomplete(): List<ExpiredMessage> {
        val now = nanoTimeProvider()
        val expired = mutableListOf<ExpiredMessage>()
        synchronized(lock) {
            val iterator = inFlight.entries.iterator()
            while (iterator.hasNext()) {
                val (msgId, entry) = iterator.next()
                if (now - entry.lastUpdateNanoTime >= incompleteTimeoutNanos) {
                    iterator.remove()
                    expired.add(
                        ExpiredMessage(
                            messageId = msgId,
                            sequenceNumber = entry.sequenceNumber,
                            totalChunks = entry.totalChunks,
                            receivedChunks = entry.uniqueReceived,
                            missingChunks = (entry.totalChunks - entry.uniqueReceived).coerceAtLeast(0),
                            duplicateChunks = entry.duplicateCount,
                            outOfOrderChunks = entry.outOfOrderCount
                        )
                    )
                }
            }
        }
        return expired
    }

    fun clear() {
        synchronized(lock) {
            inFlight.clear()
            completedHistory.clear()
        }
    }

    private fun rememberCompletedLocked(messageId: String, ack: TestProtocol.ChunkAck) {
        completedHistory[messageId] = ack
        if (completedHistory.size > 512) {
            val oldestKey = completedHistory.keys.firstOrNull()
            if (oldestKey != null) {
                completedHistory.remove(oldestKey)
            }
        }
    }
}

/**
 * Decodes newline-delimited UTF-8 frames from an InputStream across arbitrary partial reads
 * and coalesced frames without assuming one read equals one complete chunk.
 */
class StreamLineDecoder(
    private val inputStream: InputStream,
    private val readBufferSize: Int = 2048,
    private val maxLineBytes: Int = 131_072
) {
    private val buffer = ByteArray(readBufferSize.coerceAtLeast(1))
    private val lineAccumulator = ByteArrayOutputStream()

    @Throws(IOException::class)
    fun readLines(onLine: (String) -> Unit): Boolean {
        while (true) {
            val count = inputStream.read(buffer)
            if (count == -1) {
                return true
            }
            for (i in 0 until count) {
                val b = buffer[i]
                if (b == '\n'.code.toByte()) {
                    emitAccumulatedLine(onLine)
                } else if (b != '\r'.code.toByte()) {
                    if (lineAccumulator.size() >= maxLineBytes) {
                        lineAccumulator.reset()
                    }
                    lineAccumulator.write(b.toInt())
                }
            }
        }
    }

    private fun emitAccumulatedLine(onLine: (String) -> Unit) {
        if (lineAccumulator.size() > 0) {
            val line = String(lineAccumulator.toByteArray(), StandardCharsets.UTF_8)
            lineAccumulator.reset()
            onLine(line)
        }
    }
}

enum class SendStatus {
    PENDING,
    SENT,
    SEND_FAILED,
    CANCELLED
}

enum class AckStatus {
    PENDING,
    ACKED,
    TIMEOUT,
    FAILED,
    CANCELLED
}

data class TestMessageRecord(
    val sequenceNumber: Int,
    val messageId: String,
    val byteSize: Int,
    val totalChunks: Int = 1,
    val attempts: Int = 0,
    val sendStatus: SendStatus,
    val ackStatus: AckStatus,
    val reconstructed: Boolean = false,
    val checksumValid: Boolean? = null,
    val rttNanos: Long? = null,
    val chunkTxNanos: Long? = null,
    val reassemblyNanos: Long? = null,
    val duplicateChunks: Int = 0,
    val outOfOrderChunks: Int = 0,
    val missingChunks: Int = 0
) {
    val rttMs: Double?
        get() = rttNanos?.let { it / 1_000_000.0 }

    val chunkTxMs: Double?
        get() = chunkTxNanos?.let { it / 1_000_000.0 }

    val reassemblyMs: Double?
        get() = reassemblyNanos?.let { it / 1_000_000.0 }
}

data class TestSummaryStats(
    val totalSent: Int,
    val successfulAcks: Int,
    val fullyReceived: Int,
    val successfullyReconstructed: Int,
    val checksumMismatchCount: Int,
    val failedOrTimedOut: Int,
    val timeoutCount: Int,
    val pendingAcks: Int,
    val missingChunks: Int,
    val duplicateChunks: Int,
    val outOfOrderChunks: Int,
    val retransmissions: Int,
    val deliverySuccessPercent: Double,
    val averageRttMs: Double?,
    val medianRttMs: Double?,
    val minRttMs: Double?,
    val maxRttMs: Double?,
    val avgTxTimePerMessageMs: Double?,
    val totalChunkTxMs: Double?,
    val avgReassemblyMs: Double?
) {
    val estimatedOneWayLatencyMs: Double?
        get() = averageRttMs?.let { it / 2.0 }
}

object TestStatisticsCalculator {

    fun compute(records: List<TestMessageRecord>): TestSummaryStats {
        val totalSent = records.count { it.sendStatus == SendStatus.SENT }
        val successfulAcks = records.count { it.ackStatus == AckStatus.ACKED && it.reconstructed }
        val fullyReceived = records.count {
            it.ackStatus == AckStatus.ACKED || it.checksumValid == false
        }
        val successfullyReconstructed = records.count { it.reconstructed && it.checksumValid == true }
        val checksumMismatchCount = records.count { it.checksumValid == false }
        val timeoutCount = records.count { it.ackStatus == AckStatus.TIMEOUT }
        val pendingAcks = records.count {
            it.sendStatus == SendStatus.SENT && it.ackStatus == AckStatus.PENDING
        }
        val failedOrTimedOut = records.count {
            it.sendStatus == SendStatus.SEND_FAILED ||
                it.ackStatus == AckStatus.TIMEOUT ||
                it.ackStatus == AckStatus.FAILED
        }
        val attempted = totalSent + records.count { it.sendStatus == SendStatus.SEND_FAILED }
        val successPercent = if (attempted > 0) {
            (successfullyReconstructed * 100.0) / attempted
        } else {
            0.0
        }

        val missingChunks = records.sumOf { it.missingChunks }
        val duplicateChunks = records.sumOf { it.duplicateChunks }
        val outOfOrderChunks = records.sumOf { it.outOfOrderChunks }
        val retransmissions = records.sumOf { (it.attempts - 1).coerceAtLeast(0) }

        val sortedRttsMs = records
            .filter { it.reconstructed && it.checksumValid != false }
            .mapNotNull { it.rttMs }
            .sorted()

        val minRtt = sortedRttsMs.firstOrNull()
        val maxRtt = sortedRttsMs.lastOrNull()
        val avgRtt = if (sortedRttsMs.isNotEmpty()) sortedRttsMs.sum() / sortedRttsMs.size else null
        val medianRtt = if (sortedRttsMs.isNotEmpty()) {
            val mid = sortedRttsMs.size / 2
            if (sortedRttsMs.size % 2 == 1) {
                sortedRttsMs[mid]
            } else {
                (sortedRttsMs[mid - 1] + sortedRttsMs[mid]) / 2.0
            }
        } else {
            null
        }

        val chunkTxList = records.mapNotNull { it.chunkTxMs }
        val totalChunkTx = if (chunkTxList.isNotEmpty()) chunkTxList.sum() else null
        val avgTxPerMsg = if (chunkTxList.isNotEmpty()) chunkTxList.sum() / chunkTxList.size else null

        val reassemblyList = records.mapNotNull { it.reassemblyMs }
        val avgReassembly = if (reassemblyList.isNotEmpty()) {
            reassemblyList.sum() / reassemblyList.size
        } else {
            null
        }

        return TestSummaryStats(
            totalSent = totalSent,
            successfulAcks = successfulAcks,
            fullyReceived = fullyReceived,
            successfullyReconstructed = successfullyReconstructed,
            checksumMismatchCount = checksumMismatchCount,
            failedOrTimedOut = failedOrTimedOut,
            timeoutCount = timeoutCount,
            pendingAcks = pendingAcks,
            missingChunks = missingChunks,
            duplicateChunks = duplicateChunks,
            outOfOrderChunks = outOfOrderChunks,
            retransmissions = retransmissions,
            deliverySuccessPercent = successPercent,
            averageRttMs = avgRtt,
            medianRttMs = medianRtt,
            minRttMs = minRtt,
            maxRttMs = maxRtt,
            avgTxTimePerMessageMs = avgTxPerMsg,
            totalChunkTxMs = totalChunkTx,
            avgReassemblyMs = avgReassembly
        )
    }
}

object TestLabCsvExporter {

    fun formatCsv(
        timestampIso: String,
        sessionId: String,
        transportMode: String,
        deviceModel: String,
        androidVersion: String,
        localDeviceName: String,
        remoteDeviceName: String,
        distanceMetres: String,
        maxVerifiedDistanceMetres: String,
        configuredPayloadSizeBytes: Int,
        chunkPayloadSizeBytes: Int,
        negotiatedMtu: Int?,
        messageCount: Int,
        delayMs: Long,
        totalDurationMs: Long,
        connectionAttempts: Int,
        successfulConnections: Int,
        disconnectionsDuringTest: Int,
        rssiDbm: Int?,
        batteryBefore: BatterySnapshot?,
        batteryAfter: BatterySnapshot?,
        records: List<TestMessageRecord>,
        stats: TestSummaryStats
    ): String {
        val sb = StringBuilder()

        // Summary header matching the required experiment schema
        sb.appendLine(
            "timestamp,transport_mode,device_model,android_version,distance_m," +
                "payload_size_bytes,chunk_payload_size,negotiated_mtu,message_count," +
                "successful_messages,failed_messages,delivery_percentage,missing_chunks," +
                "duplicate_chunks,out_of_order_chunks,retransmissions,timeout_count," +
                "checksum_failures,average_rtt_ms,median_rtt_ms,min_rtt_ms,max_rtt_ms," +
                "total_duration_ms,battery_level_before,battery_level_after," +
                "charge_counter_before_uah,charge_counter_after_uah," +
                "current_before_ua,current_after_ua"
        )

        sb.append(csvEscape(timestampIso)).append(',')
        sb.append(csvEscape(transportMode)).append(',')
        sb.append(csvEscape(deviceModel)).append(',')
        sb.append(csvEscape(androidVersion)).append(',')
        sb.append(csvEscape(distanceMetres.ifBlank { "N/A" })).append(',')
        sb.append(configuredPayloadSizeBytes).append(',')
        sb.append(chunkPayloadSizeBytes).append(',')
        sb.append(negotiatedMtu?.toString() ?: "").append(',')
        sb.append(messageCount).append(',')
        sb.append(stats.successfullyReconstructed).append(',')
        sb.append(stats.failedOrTimedOut).append(',')
        sb.append(String.format(Locale.US, "%.2f", stats.deliverySuccessPercent)).append(',')
        sb.append(stats.missingChunks).append(',')
        sb.append(stats.duplicateChunks).append(',')
        sb.append(stats.outOfOrderChunks).append(',')
        sb.append(stats.retransmissions).append(',')
        sb.append(stats.timeoutCount).append(',')
        sb.append(stats.checksumMismatchCount).append(',')
        sb.append(stats.averageRttMs?.let(::formatMs) ?: "").append(',')
        sb.append(stats.medianRttMs?.let(::formatMs) ?: "").append(',')
        sb.append(stats.minRttMs?.let(::formatMs) ?: "").append(',')
        sb.append(stats.maxRttMs?.let(::formatMs) ?: "").append(',')
        sb.append(totalDurationMs).append(',')
        sb.append(batteryBefore?.levelPercent?.toString() ?: "").append(',')
        sb.append(batteryAfter?.levelPercent?.toString() ?: "").append(',')
        sb.append(batteryBefore?.chargeCounterUah?.toString() ?: "").append(',')
        sb.append(batteryAfter?.chargeCounterUah?.toString() ?: "").append(',')
        sb.append(batteryBefore?.currentNowUa?.toString() ?: "").append(',')
        sb.appendLine(batteryAfter?.currentNowUa?.toString() ?: "")

        sb.appendLine()
        sb.appendLine(
            "session_id,sequence_number,message_id,payload_size_bytes,total_chunks,attempts," +
                "send_status,ack_status,reconstructed,checksum_valid,rtt_ms,chunk_tx_ms," +
                "reassembly_ms,missing_chunks,duplicate_chunks,out_of_order_chunks"
        )

        val safeSession = csvEscape(sessionId)
        for (record in records) {
            sb.append(safeSession).append(',')
            sb.append(record.sequenceNumber).append(',')
            sb.append(csvEscape(record.messageId)).append(',')
            sb.append(record.byteSize).append(',')
            sb.append(record.totalChunks).append(',')
            sb.append(record.attempts).append(',')
            sb.append(record.sendStatus.name).append(',')
            sb.append(record.ackStatus.name).append(',')
            sb.append(record.reconstructed).append(',')
            sb.append(record.checksumValid?.toString() ?: "").append(',')
            sb.append(record.rttMs?.let(::formatMs) ?: "").append(',')
            sb.append(record.chunkTxMs?.let(::formatMs) ?: "").append(',')
            sb.append(record.reassemblyMs?.let(::formatMs) ?: "").append(',')
            sb.append(record.missingChunks).append(',')
            sb.append(record.duplicateChunks).append(',')
            sb.appendLine(record.outOfOrderChunks)
        }

        sb.appendLine()
        sb.appendLine("additional_metric,value")
        sb.appendLine("session_id,$safeSession")
        sb.appendLine("local_device,${csvEscape(localDeviceName)}")
        sb.appendLine("remote_device,${csvEscape(remoteDeviceName)}")
        sb.appendLine("delay_ms,$delayMs")
        sb.appendLine("connection_attempts,$connectionAttempts")
        sb.appendLine("successful_connections,$successfulConnections")
        sb.appendLine("disconnections_during_test,$disconnectionsDuringTest")
        sb.appendLine("rssi_dbm,${rssiDbm?.toString() ?: "Unavailable"}")
        sb.appendLine("max_verified_distance_m,${csvEscape(maxVerifiedDistanceMetres.ifBlank { "Not recorded" })}")
        sb.appendLine("avg_tx_time_per_message_ms,${stats.avgTxTimePerMessageMs?.let(::formatMs) ?: "Unavailable"}")
        sb.appendLine("total_chunk_tx_ms,${stats.totalChunkTxMs?.let(::formatMs) ?: "Unavailable"}")
        sb.appendLine("avg_reassembly_ms,${stats.avgReassemblyMs?.let(::formatMs) ?: "Unavailable"}")
        sb.appendLine(
            "estimated_one_way_latency_rtt_half_ms," +
                (stats.estimatedOneWayLatencyMs?.let(::formatMs) ?: "Unavailable")
        )
        sb.appendLine("battery_voltage_before_mv,${batteryBefore?.voltageMv?.toString() ?: "Unavailable"}")
        sb.appendLine("battery_voltage_after_mv,${batteryAfter?.voltageMv?.toString() ?: "Unavailable"}")
        sb.appendLine("battery_temp_before_c,${batteryBefore?.temperatureC?.let { formatMs(it) } ?: "Unavailable"}")
        sb.appendLine("battery_temp_after_c,${batteryAfter?.temperatureC?.let { formatMs(it) } ?: "Unavailable"}")
        return sb.toString()
    }

    private fun formatMs(value: Double): String {
        val rounded = (value * 100.0).roundToInt() / 100.0
        return String.format(Locale.US, "%.2f", rounded)
    }

    private fun csvEscape(raw: String): String {
        return if (raw.contains(',') || raw.contains('"') || raw.contains('\n')) {
            "\"" + raw.replace("\"", "\"\"") + "\""
        } else {
            raw
        }
    }
}
