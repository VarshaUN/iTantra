package com.itantra.transceiver.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormalizerTest {

    @Test
    fun indicDigitsBecomeAscii() {
        assertEquals("7 बजे 45 मिनट", TextNormalizer.normalizeForTts("७ बजे ४५ मिनट"))
        assertEquals("123", TextNormalizer.normalizeForTts("೧೨೩"))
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
