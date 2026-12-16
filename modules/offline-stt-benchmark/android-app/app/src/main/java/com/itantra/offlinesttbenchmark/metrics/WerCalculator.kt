package com.itantra.offlinesttbenchmark.metrics

import java.text.Normalizer
import java.util.Locale

data class WerResult(
    val wer: Double,
    val werPercent: Double,
    val cerPercent: Double,
    val substitutions: Int,
    val insertions: Int,
    val deletions: Int,
    val referenceWordCount: Int,
    val hypothesisWordCount: Int,
    val normalizedReference: String,
    val normalizedHypothesis: String,
)

object WerCalculator {
    private val PUNCTUATION_REGEX = Regex("[\\p{P}\\p{S}&&[^\\p{M}]]+")
    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Normalizes Unicode text using NFC so Devanagari and Kannada combining signs remain intact,
     * strips punctuation/symbols (e.g., '.', ',', '।', '॥', '?'), and collapses whitespace.
     */
    fun normalizeText(input: String): String {
        val nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
        val noPunct = PUNCTUATION_REGEX.replace(nfc, " ")
        return WHITESPACE_REGEX.replace(noPunct.trim().lowercase(Locale.ROOT), " ")
    }

    fun tokenizeWords(input: String): List<String> {
        val normalized = normalizeText(input)
        return if (normalized.isEmpty()) emptyList() else normalized.split(" ")
    }

    fun compute(reference: String, hypothesis: String): WerResult {
        val normRef = normalizeText(reference)
        val normHyp = normalizeText(hypothesis)
        val refWords = if (normRef.isEmpty()) emptyList() else normRef.split(" ")
        val hypWords = if (normHyp.isEmpty()) emptyList() else normHyp.split(" ")

        val wordOps = computeEditOperations(refWords, hypWords)
        val refLen = refWords.size
        val wer = when {
            refLen == 0 && hypWords.isEmpty() -> 0.0
            refLen == 0 -> 1.0
            else -> wordOps.totalErrors.toDouble() / refLen.toDouble()
        }

        val refChars = normRef.replace(" ", "").toList()
        val hypChars = normHyp.replace(" ", "").toList()
        val charOps = computeEditOperations(refChars, hypChars)
        val cer = when {
            refChars.isEmpty() && hypChars.isEmpty() -> 0.0
            refChars.isEmpty() -> 1.0
            else -> charOps.totalErrors.toDouble() / refChars.size.toDouble()
        }

        return WerResult(
            wer = wer,
            werPercent = wer * 100.0,
            cerPercent = cer * 100.0,
            substitutions = wordOps.substitutions,
            insertions = wordOps.insertions,
            deletions = wordOps.deletions,
            referenceWordCount = refLen,
            hypothesisWordCount = hypWords.size,
            normalizedReference = normRef,
            normalizedHypothesis = normHyp,
        )
    }

    private data class EditOps(
        val substitutions: Int,
        val insertions: Int,
        val deletions: Int,
    ) {
        val totalErrors: Int get() = substitutions + insertions + deletions
    }

    private fun <T> computeEditOperations(ref: List<T>, hyp: List<T>): EditOps {
        val m = ref.size
        val n = hyp.size
        val dp = Array(m + 1) { IntArray(n + 1) }

        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j

        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                val sub = dp[i - 1][j - 1] + cost
                val del = dp[i - 1][j] + 1
                val ins = dp[i][j - 1] + 1
                dp[i][j] = minOf(sub, del, ins)
            }
        }

        var i = m
        var j = n
        var subs = 0
        var ins = 0
        var del = 0

        while (i > 0 || j > 0) {
            when {
                i > 0 && j > 0 && ref[i - 1] == hyp[j - 1] && dp[i][j] == dp[i - 1][j - 1] -> {
                    i--
                    j--
                }
                i > 0 && j > 0 && dp[i][j] == dp[i - 1][j - 1] + 1 -> {
                    subs++
                    i--
                    j--
                }
                i > 0 && dp[i][j] == dp[i - 1][j] + 1 -> {
                    del++
                    i--
                }
                else -> {
                    ins++
                    j--
                }
            }
        }

        return EditOps(substitutions = subs, insertions = ins, deletions = del)
    }
}
