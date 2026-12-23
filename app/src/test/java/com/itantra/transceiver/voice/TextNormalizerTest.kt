package com.itantra.transceiver.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormalizerTest {

    @Test
    fun indicDigitsBecomeAscii() {
        assertEquals("7 बजे 45 मिनट", TextNormalizer.normalizeForTts("७ बजे ४५ मिनट"))
        assertEquals("123", TextNormalizer.normalizeForTts("೧೨೩"))
        assertEquals("7 45 4", TextNormalizer.normalizeForTts("୭ ୪୫ ୪"))
        assertEquals("56", TextNormalizer.normalizeForTts("௫௬"))
        assertEquals("89", TextNormalizer.normalizeForTts("೮೯"))
    }

    @Test
    fun englishNumbersAndTimesBecomeWords() {
        assertEquals(
            "Train at seven forty five from platform four.",
            TextNormalizer.normalizeForTts("Train at 7:45 from platform 4.", VoiceLanguage.ENGLISH)
        )
        assertEquals(
            "Arrive fifteen minutes early.",
            TextNormalizer.normalizeForTts("Arrive 15 minutes early.", VoiceLanguage.ENGLISH)
        )
    }

    @Test
    fun odiaDigitsAndNumbersBecomeOdiaWords() {
        assertEquals(
            "ପ୍ଲାଟଫର୍ମ ଚାରି ଏବଂ ପନ୍ଦର ମିନିଟ।",
            TextNormalizer.normalizeForTts("ପ୍ଲାଟଫର୍ମ ୪ ଏବଂ ୧୫ ମିନିଟ।", VoiceLanguage.ODIA)
        )
        assertEquals(
            "ସାତ ଟା ପଇଁଚାଳିଶ ମିନିଟ",
            TextNormalizer.normalizeForTts("୭:୪୫", VoiceLanguage.ODIA)
        )
    }

    @Test
    fun whitespaceIsCollapsed() {
        assertEquals("a b c", TextNormalizer.normalizeForTts("  a   b \n c "))
    }

    @Test
    fun blankTextGivesNoChunks() {
        assertTrue(TextNormalizer.splitForTts("   ").isEmpty())
    }

    @Test
    fun splitsOnSentenceEndsIncludingDanda() {
        assertEquals(
            listOf("Hello there.", "How are you?", "Fine!"),
            TextNormalizer.splitForTts("Hello there. How are you? Fine!")
        )
        assertEquals(2, TextNormalizer.splitForTts("मैं ठीक हूँ। आप कैसे हैं।").size)
    }

    @Test
    fun longSentencesAreSplitWithoutLosingWords() {
        val long = "word ".repeat(100).trim()
        val chunks = TextNormalizer.splitForTts(long, 60)
        assertTrue(chunks.all { it.length <= 60 })
        assertEquals(long, chunks.joinToString(" "))
    }
}
