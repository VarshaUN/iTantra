package com.itantra.transceiver.voice

import java.util.Locale
import java.util.zip.CRC32

/**
 * Compact text protocol carried over the existing Bluetooth line transport (RFCOMM or BLE).
 *
 *   V2 data:  V2|<msgId>|<lang>|<MSG|SOS>|<sender>|<crc32Hex>|<text>
 *   V2 ACK:   V2ACK|<msgId>|<ok|badcrc>|<receiver>
 *   Legacy:   V1|<lang>|<MSG|SOS>|<text>   (still accepted on decode for backwards compatibility)
 *
 * Only UTF-8 text crosses Bluetooth (never audio), keeping payloads tiny while adding sender identity,
 * CRC32 integrity verification, and application-level ACK/retry support for voice and SOS messages.
 */
object VoiceProtocol {
    const val V1_PREFIX = "V1|"
    const val V2_PREFIX = "V2|"
    const val ACK_PREFIX = "V2ACK|"
    const val MAX_TEXT_CHARS = 400
    const val MAX_SENDER_CHARS = 32
    const val MAX_ID_CHARS = 16

    enum class Kind { MSG, SOS }

    data class VoiceMessage(
        val language: VoiceLanguage,
        val kind: Kind,
        val text: String,
        val messageId: String = "",
        val sender: String = "",
        val crcOk: Boolean = true,
        val version: Int = 2,
    )

    data class VoiceAck(
        val messageId: String,
        val status: String,
        val receiver: String,
    ) {
        val ok: Boolean get() = status == ACK_OK
    }

    const val ACK_OK = "ok"
    const val ACK_BAD_CRC = "badcrc"

    fun isVoiceLine(line: String): Boolean =
        line.startsWith(V2_PREFIX) || line.startsWith(V1_PREFIX) || line.startsWith(ACK_PREFIX)

    fun isAckLine(line: String): Boolean = line.startsWith(ACK_PREFIX)

    fun sanitize(text: String): String =
        text.replace('\r', ' ')
            .replace('\n', ' ')
            .replace('\u0002', ' ')
            .trim()
            .take(MAX_TEXT_CHARS)

    fun sanitizeSender(sender: String): String {
        val cleaned = sender
            .replace('|', ' ')
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace('\u0002', ' ')
            .trim()
            .take(MAX_SENDER_CHARS)
        return cleaned.ifEmpty { "Unknown" }
    }

    fun sanitizeId(id: String): String =
        id.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(MAX_ID_CHARS)

    fun computeCrc32Hex(text: String): String {
        val crc = CRC32()
        crc.update(text.toByteArray(Charsets.UTF_8))
        return String.format(Locale.US, "%08x", crc.value)
    }

    private fun crcPayload(
        messageId: String,
        language: VoiceLanguage,
        kind: Kind,
        sender: String,
        text: String,
    ): String = "$messageId|${language.code}|${kind.name}|$sender|$text"

    fun encode(message: VoiceMessage): String {
        val cleanText = sanitize(message.text)
        if (message.version == 1) {
            return "$V1_PREFIX${message.language.code}|${message.kind.name}|$cleanText"
        }
        val safeId = sanitizeId(message.messageId).ifEmpty { "m0" }
        val safeSender = sanitizeSender(message.sender)
        val crc = computeCrc32Hex(crcPayload(safeId, message.language, message.kind, safeSender, cleanText))
        return "$V2_PREFIX$safeId|${message.language.code}|${message.kind.name}|$safeSender|$crc|$cleanText"
    }

    fun encodeAck(ack: VoiceAck): String {
        val safeId = sanitizeId(ack.messageId)
        val safeStatus = if (ack.ok) ACK_OK else ACK_BAD_CRC
        val safeReceiver = sanitizeSender(ack.receiver)
        return "$ACK_PREFIX$safeId|$safeStatus|$safeReceiver"
    }

    fun decodeAck(line: String): VoiceAck? {
        if (!isAckLine(line)) return null
        val parts = line.split('|', limit = 4)
        if (parts.size < 4) return null
        val msgId = sanitizeId(parts[1])
        if (msgId.isEmpty()) return null
        val status = parts[2]
        if (status != ACK_OK && status != ACK_BAD_CRC) return null
        val receiver = sanitizeSender(parts[3])
        return VoiceAck(msgId, status, receiver)
    }

    /** Returns null if [line] is not a well-formed V1 or V2 voice line. */
    fun decode(line: String): VoiceMessage? {
        if (line.startsWith(V2_PREFIX)) {
            val parts = line.split('|', limit = 7)
            if (parts.size < 7) return null
            val msgId = sanitizeId(parts[1])
            if (msgId.isEmpty()) return null
            val language = VoiceLanguage.fromCode(parts[2]) ?: return null
            val kind = Kind.entries.firstOrNull { it.name == parts[3] } ?: return null
            val sender = sanitizeSender(parts[4])
            val expectedCrc = parts[5].trim().lowercase(Locale.US)
            if (expectedCrc.length != 8) return null
            val text = parts[6].trim()
            if (kind == Kind.MSG && text.isEmpty()) return null
            val actualCrc = computeCrc32Hex(crcPayload(msgId, language, kind, sender, text))
            return VoiceMessage(
                language = language,
                kind = kind,
                text = text,
                messageId = msgId,
                sender = sender,
                crcOk = (actualCrc == expectedCrc),
                version = 2,
            )
        }
        if (line.startsWith(V1_PREFIX)) {
            val parts = line.split('|', limit = 4)
            if (parts.size < 4) return null
            val language = VoiceLanguage.fromCode(parts[1]) ?: return null
            val kind = Kind.entries.firstOrNull { it.name == parts[2] } ?: return null
            val text = parts[3].trim()
            if (kind == Kind.MSG && text.isEmpty()) return null
            return VoiceMessage(
                language = language,
                kind = kind,
                text = text,
                messageId = "",
                sender = "",
                crcOk = true,
                version = 1,
            )
        }
        return null
    }

    fun csvEscape(value: String): String {
        return if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + value.replace("\"", "\"\"") + "\""
        } else {
            value
        }
    }

    /** Exact 16 kHz, 16-bit mono PCM byte count = 32,000 bytes per second. */
    const val RAW_PCM_BYTES_PER_SEC = 32_000f

    /** Codec2 1,200 bps equivalent byte count = 150 bytes per second (reference baseline). */
    const val CODEC2_1200_BYTES_PER_SEC = 150f

    fun rawPcmBytes(audioSec: Float): Int = (audioSec.coerceAtLeast(0f) * RAW_PCM_BYTES_PER_SEC).toInt()

    fun codec2Bytes(audioSec: Float): Int = (audioSec.coerceAtLeast(0f) * CODEC2_1200_BYTES_PER_SEC).toInt()

    fun compressionRatio(baselineBytes: Int, wireBytes: Int): Double? {
        if (baselineBytes <= 0 || wireBytes <= 0) return null
        return baselineBytes.toDouble() / wireBytes.toDouble()
    }
}
