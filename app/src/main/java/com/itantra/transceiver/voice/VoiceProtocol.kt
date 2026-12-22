package com.itantra.transceiver.voice

/**
 * Tiny text protocol carried over the existing Bluetooth line transport.
 *
 *   V1|<lang>|<MSG|SOS>|<text>
 *
 * The transport already frames lines (RFCOMM newline / BLE chunk framer) and handles UTF-8, so a voice
 * message is simply a text line. Only the text travels over the air (not audio), which is what keeps the
 * payload tiny (typically < 300 bytes).
 */
object VoiceProtocol {
    const val PREFIX = "V1|"
    const val MAX_TEXT_CHARS = 400

    enum class Kind { MSG, SOS }

    data class VoiceMessage(
        val language: VoiceLanguage,
        val kind: Kind,
        val text: String,
    )

    fun isVoiceLine(line: String): Boolean = line.startsWith(PREFIX)

    fun sanitize(text: String): String =
        text.replace('\r', ' ')
            .replace('\n', ' ')
            .replace('\u0002', ' ')
            .trim()
            .take(MAX_TEXT_CHARS)

    fun encode(message: VoiceMessage): String {
        val clean = sanitize(message.text)
        return "$PREFIX${message.language.code}|${message.kind.name}|$clean"
    }

    /** Returns null if [line] is not a well-formed voice line. */
    fun decode(line: String): VoiceMessage? {
        if (!isVoiceLine(line)) return null
        val parts = line.split('|', limit = 4)
        if (parts.size < 4) return null
        val language = VoiceLanguage.fromCode(parts[1]) ?: return null
        val kind = Kind.entries.firstOrNull { it.name == parts[2] } ?: return null
        val text = parts[3].trim()
        if (kind == Kind.MSG && text.isEmpty()) return null
        return VoiceMessage(language, kind, text)
    }
}
