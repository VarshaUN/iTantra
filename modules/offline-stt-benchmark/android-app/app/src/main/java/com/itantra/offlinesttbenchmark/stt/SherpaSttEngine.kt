package com.itantra.offlinesttbenchmark.stt

import android.os.SystemClock
import com.itantra.offlinesttbenchmark.audio.PcmAudioProcessor
import com.itantra.offlinesttbenchmark.metrics.MemoryProfiler
import com.itantra.offlinesttbenchmark.metrics.PeakMemoryReport
import com.itantra.offlinesttbenchmark.model.ModelArchitecture
import com.itantra.offlinesttbenchmark.model.ModelFilesSpec
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.io.File

data class LoadedModelInfo(
    val spec: ModelFilesSpec,
    val modelDir: File,
    val totalSizeBytes: Long,
    val loadTimeMs: Long,
    val loadMemoryReport: PeakMemoryReport,
    val numThreads: Int,
)

data class TranscriptionOutput(
    val text: String,
    val executionTimeMs: Long,
    val memoryReport: PeakMemoryReport,
)

class SherpaSttEngine {
    private var recognizer: OfflineRecognizer? = null
    var loadedModelInfo: LoadedModelInfo? = null
        private set

    fun isLoadedFor(spec: ModelFilesSpec, numThreads: Int): Boolean {
        val current = loadedModelInfo ?: return false
        return recognizer != null &&
            current.spec.family == spec.family &&
            current.spec.language == spec.language &&
            current.numThreads == numThreads
    }

    @Synchronized
    fun loadModel(
        spec: ModelFilesSpec,
        modelDir: File,
        numThreads: Int = 4,
    ): LoadedModelInfo {
        release()

        val primaryFile = File(modelDir, spec.primaryModelRelPath)
        val tokensFile = File(modelDir, spec.tokensRelPath)
        require(primaryFile.exists()) { "Missing model file: ${primaryFile.absolutePath}" }
        require(tokensFile.exists()) { "Missing tokens file: ${tokensFile.absolutePath}" }

        var totalBytes = primaryFile.length() + tokensFile.length()

        val modelConfig = when (spec.family.architecture) {
            ModelArchitecture.NEMO_CTC -> {
                OfflineModelConfig(
                    nemo = OfflineNemoEncDecCtcModelConfig(
                        model = primaryFile.absolutePath,
                    ),
                    tokens = tokensFile.absolutePath,
                    numThreads = numThreads,
                    debug = true,
                    provider = "cpu",
                )
            }

            ModelArchitecture.WHISPER -> {
                val decoderRel = spec.decoderModelRelPath
                    ?: throw IllegalStateException("Whisper spec missing decoder path")
                val decoderFile = File(modelDir, decoderRel)
                require(decoderFile.exists()) {
                    "Missing Whisper decoder file: ${decoderFile.absolutePath}"
                }
                totalBytes += decoderFile.length()

                OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = primaryFile.absolutePath,
                        decoder = decoderFile.absolutePath,
                        language = spec.language.code,
                        task = "transcribe",
                    ),
                    tokens = tokensFile.absolutePath,
                    numThreads = numThreads,
                    debug = true,
                    provider = "cpu",
                )
            }
        }

        val recognizerConfig = OfflineRecognizerConfig(
            featConfig = FeatureConfig(
                sampleRate = PcmAudioProcessor.TARGET_SAMPLE_RATE,
                featureDim = 80,
                dither = 0.0f,
            ),
            modelConfig = modelConfig,
            decodingMethod = "greedy_search",
        )

        val startMs = SystemClock.elapsedRealtime()
        val (created, memReport) = MemoryProfiler.measurePeakMemory {
            OfflineRecognizer(
                assetManager = null,
                config = recognizerConfig,
            )
        }
        val loadTimeMs = SystemClock.elapsedRealtime() - startMs

        recognizer = created
        val info = LoadedModelInfo(
            spec = spec,
            modelDir = modelDir,
            totalSizeBytes = totalBytes,
            loadTimeMs = loadTimeMs,
            loadMemoryReport = memReport,
            numThreads = numThreads,
        )
        loadedModelInfo = info
        return info
    }

    @Synchronized
    fun transcribe(samples16kMono: FloatArray): TranscriptionOutput {
        val activeRecognizer = recognizer
            ?: throw IllegalStateException("Model is not loaded yet")

        val startMs = SystemClock.elapsedRealtime()
        val (text, memReport) = MemoryProfiler.measurePeakMemory {
            val stream = activeRecognizer.createStream()
            try {
                stream.acceptWaveform(samples16kMono, PcmAudioProcessor.TARGET_SAMPLE_RATE)
                activeRecognizer.decode(stream)
                activeRecognizer.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        }
        val elapsedMs = SystemClock.elapsedRealtime() - startMs

        return TranscriptionOutput(
            text = text,
            executionTimeMs = elapsedMs,
            memoryReport = memReport,
        )
    }

    @Synchronized
    fun release() {
        try {
            recognizer?.release()
        } catch (_: Throwable) {
        } finally {
            recognizer = null
            loadedModelInfo = null
        }
    }
}
