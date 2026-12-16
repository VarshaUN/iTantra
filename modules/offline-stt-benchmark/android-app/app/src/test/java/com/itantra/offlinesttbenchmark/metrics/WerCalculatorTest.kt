package com.itantra.offlinesttbenchmark.metrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WerCalculatorTest {

    @Test
    fun `exact match in Hindi Devanagari returns zero WER`() {
        val ref = "नमस्ते, आज मौसम बहुत अच्छा है।"
        val hyp = "नमस्ते आज मौसम बहुत अच्छा है"
        val res = WerCalculator.compute(ref, hyp)

        assertEquals(0.0, res.wer, 1e-6)
        assertEquals(0.0, res.werPercent, 1e-6)
        assertEquals(0, res.substitutions)
        assertEquals(0, res.insertions)
        assertEquals(0, res.deletions)
        assertEquals(6, res.referenceWordCount)
    }

    @Test
    fun `exact match in Kannada returns zero WER`() {
        val ref = "ನಮಸ್ಕಾರ, ನೀವು ಹೇಗಿದ್ದೀರಿ?"
        val hyp = "ನಮಸ್ಕಾರ ನೀವು ಹೇಗಿದ್ದೀರಿ"
        val res = WerCalculator.compute(ref, hyp)

        assertEquals(0.0, res.werPercent, 1e-6)
        assertEquals(3, res.referenceWordCount)
    }

    @Test
    fun `computes substitutions insertions and deletions accurately`() {
        val ref = "आज सुबह मौसम बहुत अच्छा है"
        val hyp = "कल मौसम बहुत सुंदर है कृपया"
        // Alignment: (आज->कल sub, सुबह del), मौसम, बहुत, अच्छा->सुंदर sub, है, कृपया ins
        // Unique minimum edit distance: 4 errors over 6 reference words => S=2, I=1, D=1
        val res = WerCalculator.compute(ref, hyp)

        assertEquals(6, res.referenceWordCount)
        assertEquals(2, res.substitutions)
        assertEquals(1, res.insertions)
        assertEquals(1, res.deletions)
        assertEquals(4.0 / 6.0, res.wer, 1e-6)
        assertEquals((4.0 / 6.0) * 100.0, res.werPercent, 1e-4)
    }

    @Test
    fun `nfd vs nfc unicode normalization matches Devanagari nukta and vowel signs`() {
        val nfc = "\u0915\u093c" // क़ composed/canonical
        val decomp = java.text.Normalizer.normalize(nfc, java.text.Normalizer.Form.NFD)
        val res = WerCalculator.compute(nfc, decomp)

        assertEquals(0.0, res.werPercent, 1e-6)
        assertTrue(res.normalizedReference == res.normalizedHypothesis)
    }
}
