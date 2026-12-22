package com.itantra.transceiver.voice

/** Text clean-up before speech synthesis, plus sentence chunking so playback can start early. */
object TextNormalizer {

    /**
     * Piper/espeak-ng reads ASCII digits correctly in Hindi and Kannada, but the Indic digit glyphs
     * (e.g. Odia digits were silently skipped in the TTS benchmark) are not reliably handled, so map
     * Devanagari (०-९) and Kannada (೦-೯) digits to ASCII.
     */
    fun normalizeForTts(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) {
            sb.append(
                when (c) {
                    in '\u0966'..'\u096F' -> '0' + (c - '\u0966')
                    in '\u0CE6'..'\u0CEF' -> '0' + (c - '\u0CE6')
                    else -> c
                }
            )
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Splits [text] into sentence-sized chunks (at . ? ! । and newlines); any chunk longer than
     * [maxChars] is further split at commas, then at spaces. Chunks are synthesized one by one so the
     * first one can start playing while the rest are still being generated.
     */
    fun splitForTts(text: String, maxChars: Int = 120): List<String> {
        val normalized = normalizeForTts(text)
        if (normalized.isEmpty()) return emptyList()

        val sentences = Regex("(?<=[.?!\u0964])\\s+").split(normalized).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (s in sentences) {
            if (s.length <= maxChars) {
                out.add(s)
                continue
            }
            var current = StringBuilder()
            fun flush() {
                if (current.isNotBlank()) out.add(current.toString().trim())
                current = StringBuilder()
            }
            for (piece in Regex("(?<=,)\\s+").split(s)) {
                if (piece.length > maxChars) {
                    flush()
                    for (word in piece.split(' ')) {
                        if (current.length + word.length + 1 > maxChars) flush()
                        current.append(word).append(' ')
                    }
                    flush()
                } else {
                    if (current.length + piece.length + 1 > maxChars) flush()
                    current.append(piece).append(' ')
                }
            }
            flush()
        }
        return out
    }
}
