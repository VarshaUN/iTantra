package com.itantra.transceiver.voice

/** Text clean-up before speech synthesis, plus sentence chunking so playback can start early. */
object TextNormalizer {

    private val TIME_REGEX = Regex("\\b(\\d{1,2}):(\\d{2})\\b")
    private val NUMBER_REGEX = Regex("\\b\\d+\\b")

    private val EN_ONES = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
        "eighteen", "nineteen"
    )
    private val EN_TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )

    // Exact 0..99 Odia number words so MMS-TTS (whose vocab lacks Odia digits ୦-୯) speaks numbers cleanly.
    private val OR_0_TO_99 = arrayOf(
        "ଶୂନ୍ୟ", "ଏକ", "ଦୁଇ", "ତିନି", "ଚାରି", "ପାଞ୍ଚ", "ଛଅ", "ସାତ", "ଆଠ", "ନଅ",
        "ଦଶ", "ଏଗାର", "ବାର", "ତେର", "ଚଉଦ", "ପନ୍ଦର", "ଷୋହଳ", "ସତର", "ଅଠର", "ଉଣେଇଶ",
        "କୋଡ଼ିଏ", "ଏକୋଇଶ", "ବାଇଶ", "ତେଇଶ", "ଚବିଶ", "ପଚିଶ", "ଛବିଶ", "ସତେଇଶ", "ଅଠେଇଶ", "ଅଣତିରିଶ",
        "ତିରିଶ", "ଏକତିରିଶ", "ବତିଶ", "ତେତିଶ", "ଚଉତିରିଶ", "ପଇଁତିରିଶ", "ଛତିଶ", "ସଇଁତିରିଶ", "ଅଠତିରିଶ", "ଅଣଚାଳିଶ",
        "ଚାଳିଶ", "ଏକଚାଳିଶ", "ବୟାଳିଶ", "ତେୟାଳିଶ", "ଚଉରାଳିଶ", "ପଇଁଚାଳିଶ", "ଛୟାଳିଶ", "ସତଚାଳିଶ", "ଅଠଚାଳିଶ", "ଅଣଚାଶ",
        "ପଚାଶ", "ଏକାବନ", "ବାବନ", "ତେପନ", "ଚଉବନ", "ପଞ୍ଚାବନ", "ଛପନ", "ସତାବନ", "ଅଠାବନ", "ଅଣଷଠି",
        "ଷାଠିଏ", "ଏକଷଠି", "ବାଷଠି", "ତେଷଠି", "ଚଉଷଠି", "ପଇଁଷଠି", "ଛଅଷଠି", "ସତଷଠି", "ଅଠଷଠି", "ଅଣସ୍ତରୀ",
        "ସତୁରୀ", "ଏକସ୍ତରୀ", "ବାସ୍ତରୀ", "ତେସ୍ତରୀ", "ଚଉସ୍ତରୀ", "ପଞ୍ଚସ୍ତରୀ", "ଛଅସ୍ତରୀ", "ସତସ୍ତରୀ", "ଅଠସ୍ତରୀ", "ଅଣାଅଶୀ",
        "ଅଶୀ", "ଏକାଅଶୀ", "ବୟାଅଶୀ", "ତେୟାଅଶୀ", "ଚଉରାଅଶୀ", "ପଞ୍ଚାଅଶୀ", "ଛୟାଅଶୀ", "ସତାଅଶୀ", "ଅଠାଅଶୀ", "ଅଣାନବେ",
        "ନବେ", "ଏକାନବେ", "ବୟାନବେ", "ତେୟାନବେ", "ଚଉରାନବେ", "ପଞ୍ଚାନବେ", "ଛୟାନବେ", "ସତାନବେ", "ଅଠାନବେ", "ଅନେଶତ"
    )

    /**
     * Maps Indic script digits (Devanagari, Bengali, Gujarati, Odia, Tamil, Telugu, Kannada,
     * Malayalam) to ASCII 0-9 and collapses whitespace.
     */
    fun normalizeForTts(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) {
            sb.append(
                when (c) {
                    in '\u0966'..'\u096F' -> '0' + (c - '\u0966') // Devanagari (hi, mr)
                    in '\u09E6'..'\u09EF' -> '0' + (c - '\u09E6') // Bengali
                    in '\u0AE6'..'\u0AEF' -> '0' + (c - '\u0AE6') // Gujarati
                    in '\u0B66'..'\u0B6F' -> '0' + (c - '\u0B66') // Odia (୦-୯)
                    in '\u0BE6'..'\u0BEF' -> '0' + (c - '\u0BE6') // Tamil
                    in '\u0C66'..'\u0C6F' -> '0' + (c - '\u0C66') // Telugu
                    in '\u0CE6'..'\u0CEF' -> '0' + (c - '\u0CE6') // Kannada
                    in '\u0D66'..'\u0D6F' -> '0' + (c - '\u0D66') // Malayalam
                    else -> c
                }
            )
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Language-aware normalization: converts Indic digits to ASCII first, then converts numbers and
     * HH:MM times into spoken words for English and Odia (whose VITS-MMS vocab skips Odia digits).
     * Piper/espeak-ng languages speak ASCII digits natively.
     */
    fun normalizeForTts(text: String, language: VoiceLanguage?): String {
        val ascii = normalizeForTts(text)
        return when (language) {
            VoiceLanguage.ENGLISH -> expandNumbers(ascii, ::numberToEnglishWords, ::timeToEnglishWords)
            VoiceLanguage.ODIA -> expandNumbers(ascii, ::numberToOdiaWords, ::timeToOdiaWords)
            else -> ascii
        }
    }

    private fun expandNumbers(
        text: String,
        numToWords: (Long) -> String,
        timeToWords: (Int, Int) -> String,
    ): String {
        val withTimes = TIME_REGEX.replace(text) { m ->
            val h = m.groupValues[1].toIntOrNull()
            val min = m.groupValues[2].toIntOrNull()
            if (h != null && min != null && h in 0..23 && min in 0..59) {
                timeToWords(h, min)
            } else {
                m.value
            }
        }
        return NUMBER_REGEX.replace(withTimes) { m ->
            val value = m.value.toLongOrNull()
            if (value != null && value <= 999_999_999L) {
                numToWords(value)
            } else {
                m.value.map { ch -> numToWords((ch - '0').toLong()) }.joinToString(" ")
            }
        }
    }

    private fun timeToEnglishWords(hours: Int, minutes: Int): String = when {
        minutes == 0 -> numberToEnglishWords(hours.toLong())
        minutes < 10 -> "${numberToEnglishWords(hours.toLong())} oh ${numberToEnglishWords(minutes.toLong())}"
        else -> "${numberToEnglishWords(hours.toLong())} ${numberToEnglishWords(minutes.toLong())}"
    }

    private fun timeToOdiaWords(hours: Int, minutes: Int): String =
        if (minutes == 0) numberToOdiaWords(hours.toLong())
        else "${numberToOdiaWords(hours.toLong())} ଟା ${numberToOdiaWords(minutes.toLong())} ମିନିଟ"

    fun numberToEnglishWords(n: Long): String {
        if (n < 0) return "minus ${numberToEnglishWords(-n)}"
        if (n < 20) return EN_ONES[n.toInt()]
        if (n < 100) {
            val rem = (n % 10).toInt()
            return EN_TENS[(n / 10).toInt()] + if (rem > 0) " ${EN_ONES[rem]}" else ""
        }
        if (n < 1000) {
            val rem = n % 100
            return "${EN_ONES[(n / 100).toInt()]} hundred" + if (rem > 0) " ${numberToEnglishWords(rem)}" else ""
        }
        if (n < 1_000_000) {
            val rem = n % 1000
            return "${numberToEnglishWords(n / 1000)} thousand" + if (rem > 0) " ${numberToEnglishWords(rem)}" else ""
        }
        val rem = n % 1_000_000
        return "${numberToEnglishWords(n / 1_000_000)} million" + if (rem > 0) " ${numberToEnglishWords(rem)}" else ""
    }

    fun numberToOdiaWords(n: Long): String {
        if (n < 0) return "ଋଣ ${numberToOdiaWords(-n)}"
        if (n < 100) return OR_0_TO_99[n.toInt()]
        if (n < 1000) {
            val rem = n % 100
            return "${OR_0_TO_99[(n / 100).toInt()]} ଶହ" + if (rem > 0) " ${numberToOdiaWords(rem)}" else ""
        }
        if (n < 100_000) {
            val rem = n % 1000
            return "${numberToOdiaWords(n / 1000)} ହଜାର" + if (rem > 0) " ${numberToOdiaWords(rem)}" else ""
        }
        // Fallback digit-by-digit for very large numbers
        return n.toString().map { OR_0_TO_99[it - '0'] }.joinToString(" ")
    }

    /**
     * Splits [text] into sentence-sized chunks (at . ? ! । ॥ and newlines); any chunk longer than
     * [maxChars] is further split at commas, then at spaces. Chunks are synthesized one by one so the
     * first one can start playing while the rest are still being generated.
     */
    fun splitForTts(
        text: String,
        maxChars: Int = 120,
        language: VoiceLanguage? = null,
    ): List<String> {
        val normalized = normalizeForTts(text, language)
        if (normalized.isEmpty()) return emptyList()

        val sentences = Regex("(?<=[.?!\u0964\u0965])\\s+").split(normalized)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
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
