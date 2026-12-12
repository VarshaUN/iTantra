package com.itantra.transceiver

import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Dedicated RFCOMM line protocol for Bluetooth Test Lab packets and ACKs.
 * Uses an STX control prefix (\u0002) so test traffic never collides with user-typed chat text.
 */
object TestProtocol {

    private const val CONTROL_PREFIX = "\u0002ITANTRA:"
    private const val TEST_TAG = "${CONTROL_PREFIX}T|"
    private const val ACK_TAG = "${CONTROL_PREFIX}A|"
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

    fun isProtocolFrame(line: String): Boolean = line.startsWith(CONTROL_PREFIX)

    /**
     * Builds a test frame padded with ASCII 'x' so the UTF-8 line matches [targetSizeBytes]
     * whenever [targetSizeBytes] is at least the header length.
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

        // Two-pass length calculation because the declared payload byte count digits can change header width.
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

    /**
     * Parses and validates an incoming test frame. Returns null if malformed or truncated.
     */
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
    val sendStatus: SendStatus,
    val ackStatus: AckStatus,
    val rttNanos: Long? = null
) {
    val rttMs: Double?
        get() = rttNanos?.let { it / 1_000_000.0 }
}

data class TestSummaryStats(
    val totalSent: Int,
    val successfulAcks: Int,
    val failedOrTimedOut: Int,
    val pendingAcks: Int,
    val deliverySuccessPercent: Double,
    val averageRttMs: Double?,
    val medianRttMs: Double?,
    val minRttMs: Double?,
    val maxRttMs: Double?
) {
    val estimatedOneWayLatencyMs: Double?
        get() = averageRttMs?.let { it / 2.0 }
}

object TestStatisticsCalculator {

    fun compute(records: List<TestMessageRecord>): TestSummaryStats {
        val totalSent = records.count { it.sendStatus == SendStatus.SENT }
        val successfulAcks = records.count { it.ackStatus == AckStatus.ACKED }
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
            (successfulAcks * 100.0) / attempted
        } else {
            0.0
        }

        val sortedRttsMs = records
            .mapNotNull { it.rttMs }
            .sorted()

        val minRtt = sortedRttsMs.firstOrNull()
        val maxRtt = sortedRttsMs.lastOrNull()
        val avgRtt = if (sortedRttsMs.isNotEmpty()) {
            sortedRttsMs.sum() / sortedRttsMs.size
        } else {
            null
        }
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

        return TestSummaryStats(
            totalSent = totalSent,
            successfulAcks = successfulAcks,
            failedOrTimedOut = failedOrTimedOut,
            pendingAcks = pendingAcks,
            deliverySuccessPercent = successPercent,
            averageRttMs = avgRtt,
            medianRttMs = medianRtt,
            minRttMs = minRtt,
            maxRttMs = maxRtt
        )
    }
}

object TestLabCsvExporter {

    fun formatCsv(
        sessionId: String,
        transportMode: String,
        localDeviceName: String,
        remoteDeviceName: String,
        configuredMessageSizeBytes: Int,
        actualMessageSizeBytes: Int,
        distanceMetres: String,
        delayMs: Long,
        records: List<TestMessageRecord>,
        stats: TestSummaryStats
    ): String {
        val sb = StringBuilder()
        sb.appendLine(
            "session_id,transport_mode,local_device,remote_device,configured_size_bytes," +
                "actual_size_bytes,distance_m,delay_ms,sequence_number,message_id," +
                "send_status,ack_status,rtt_ms"
        )

        val safeSession = csvEscape(sessionId)
        val safeTransport = csvEscape(transportMode)
        val safeLocal = csvEscape(localDeviceName)
        val safeRemote = csvEscape(remoteDeviceName)
        val safeDistance = csvEscape(distanceMetres.ifBlank { "N/A" })

        for (record in records) {
            val rttFormatted = record.rttMs?.let { formatMs(it) } ?: ""
            sb.append(safeSession).append(',')
            sb.append(safeTransport).append(',')
            sb.append(safeLocal).append(',')
            sb.append(safeRemote).append(',')
            sb.append(configuredMessageSizeBytes).append(',')
            sb.append(actualMessageSizeBytes).append(',')
            sb.append(safeDistance).append(',')
            sb.append(delayMs).append(',')
            sb.append(record.sequenceNumber).append(',')
            sb.append(csvEscape(record.messageId)).append(',')
            sb.append(record.sendStatus.name).append(',')
            sb.append(record.ackStatus.name).append(',')
            sb.appendLine(rttFormatted)
        }

        sb.appendLine()
        sb.appendLine("summary_metric,value")
        sb.appendLine("session_id,$safeSession")
        sb.appendLine("transport_mode,$safeTransport")
        sb.appendLine("local_device,$safeLocal")
        sb.appendLine("remote_device,$safeRemote")
        sb.appendLine("configured_message_size_bytes,$configuredMessageSizeBytes")
        sb.appendLine("actual_message_size_bytes,$actualMessageSizeBytes")
        sb.appendLine("distance_m,$safeDistance")
        sb.appendLine("total_messages_sent,${stats.totalSent}")
        sb.appendLine("successful_acks,${stats.successfulAcks}")
        sb.appendLine("failed_or_timed_out,${stats.failedOrTimedOut}")
        sb.appendLine(
            "delivery_success_percent,${String.format(Locale.US, "%.2f", stats.deliverySuccessPercent)}"
        )
        sb.appendLine("avg_rtt_ms,${stats.averageRttMs?.let { formatMs(it) } ?: "N/A"}")
        sb.appendLine("median_rtt_ms,${stats.medianRttMs?.let { formatMs(it) } ?: "N/A"}")
        sb.appendLine("min_rtt_ms,${stats.minRttMs?.let { formatMs(it) } ?: "N/A"}")
        sb.appendLine("max_rtt_ms,${stats.maxRttMs?.let { formatMs(it) } ?: "N/A"}")
        sb.appendLine(
            "estimated_one_way_latency_rtt_half_ms," +
                (stats.estimatedOneWayLatencyMs?.let { formatMs(it) } ?: "N/A")
        )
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
