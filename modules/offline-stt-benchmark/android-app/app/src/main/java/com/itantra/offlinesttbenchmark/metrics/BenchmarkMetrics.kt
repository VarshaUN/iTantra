package com.itantra.offlinesttbenchmark.metrics

import android.os.Build
import com.itantra.offlinesttbenchmark.model.ModelFamily
import com.itantra.offlinesttbenchmark.model.SttLanguage
import java.util.Locale

data class BenchmarkResult(
    val language: SttLanguage,
    val modelFamily: ModelFamily,
    val modelFileSizeBytes: Long,
    val modelLoadTimeMs: Long,
    val audioFileName: String,
    val originalFormat: String,
    val originalSampleRate: Int,
    val originalChannels: Int,
    val wasAudioConverted: Boolean,
    val preprocessingTimeMs: Long,
    val audioDurationSec: Double,
    val transcriptionTimeMs: Long,
    val realTimeFactor: Double,
    val baselineRssMb: Double,
    val peakRssMb: Double,
    val vmHwmMb: Double,
    val peakPssMb: Double,
    val peakNativeHeapMb: Double,
    val isOfflineAtInference: Boolean,
    val numThreads: Int,
    val recognizedText: String,
    val referenceText: String = "",
    val werResult: WerResult? = null,
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
) {
    val modelSizeMb: Double get() = modelFileSizeBytes / (1024.0 * 1024.0)

    fun withReference(reference: String): BenchmarkResult {
        val trimmed = reference.trim()
        val wer = if (trimmed.isEmpty()) null else WerCalculator.compute(trimmed, recognizedText)
        return copy(referenceText = trimmed, werResult = wer)
    }

    fun toMarkdownReport(): String {
        val werText = werResult?.let {
            String.format(
                Locale.US,
                "%.2f%% (S=%d, I=%d, D=%d, N=%d)",
                it.werPercent,
                it.substitutions,
                it.insertions,
                it.deletions,
                it.referenceWordCount,
            )
        } ?: "Pending reference transcript"

        return buildString {
            appendLine("### Physical Device Benchmark Result — ${language.displayName}")
            appendLine("- **Device:** $deviceModel ($androidVersion)")
            appendLine("- **Model:** ${modelFamily.displayName} (`${modelFamily.sourceRepo}`)")
            appendLine("- **Fallback Model?:** ${if (modelFamily.isFallback) "Yes" else "No (Primary IndicConformer INT8)"}")
            appendLine("- **Threads:** $numThreads (CPU)")
            appendLine("- **Model Size on Disk:** ${String.format(Locale.US, "%.2f MB (%d bytes)", modelSizeMb, modelFileSizeBytes)}")
            appendLine("- **Model Load Time:** $modelLoadTimeMs ms")
            appendLine("- **Audio File:** `$audioFileName` ($originalFormat, ${originalSampleRate} Hz, ${originalChannels} ch, converted=$wasAudioConverted)")
            appendLine("- **Audio Preprocessing Time:** $preprocessingTimeMs ms")
            appendLine("- **Audio Duration:** ${String.format(Locale.US, "%.3f s", audioDurationSec)}")
            appendLine("- **Transcription Execution Time:** $transcriptionTimeMs ms")
            appendLine("- **Real-Time Factor (RTF):** ${String.format(Locale.US, "%.4f", realTimeFactor)}")
            appendLine("- **Peak RAM (Process RSS / VmHWM / PSS / Native):** ${String.format(Locale.US, "%.1f MB / %.1f MB / %.1f MB / %.1f MB", peakRssMb, vmHwmMb, peakPssMb, peakNativeHeapMb)}")
            appendLine("- **Offline Execution Verified:** ${if (isOfflineAtInference) "YES (No active network connection)" else "NO (Device had active network during test — re-run in Airplane Mode)"}")
            appendLine("- **WER:** $werText")
            appendLine("- **Recognized Output:**")
            appendLine("  > $recognizedText")
            if (referenceText.isNotBlank()) {
                appendLine("- **Reference Transcript:**")
                appendLine("  > $referenceText")
            }
        }
    }

    companion object {
        fun computeRtf(transcriptionTimeMs: Long, audioDurationSec: Double): Double {
            if (audioDurationSec <= 0.0) return 0.0
            return (transcriptionTimeMs / 1000.0) / audioDurationSec
        }
    }
}
