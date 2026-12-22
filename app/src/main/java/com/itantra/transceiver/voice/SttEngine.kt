package com.itantra.transceiver.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig

/**
 * Offline speech-to-text using AI4Bharat IndicConformer INT8 (NeMo CTC) through sherpa-onnx.
 * Configuration mirrors the benchmarked setup in modules/offline-stt-benchmark (SherpaSttEngine).
 *
 * Only one language model is kept in memory at a time (~600 MB peak RAM was measured on a Galaxy S23 FE),
 * so switching language reloads the model.
 */
class SttEngine(private val paths: VoiceModelPaths) {

    private var recognizer: OfflineRecognizer? = null
    private var loadedLanguage: VoiceLanguage? = null

    /** Loads the model for [lang] if needed. Returns load time in ms (0 if it was already loaded). */
    @Synchronized
    fun ensureLoaded(lang: VoiceLanguage): Long {
        require(lang.sttSupported) { "Speech recognition is not available for ${lang.displayName}" }
        if (loadedLanguage == lang && recognizer != null) return 0L
        check(paths.sttReady(lang)) {
            "${lang.displayName} speech model is missing. Download it from the Voice tab or run scripts/fetch_models.py"
        }
        release()

        val modelConfig = OfflineModelConfig(
            nemo = OfflineNemoEncDecCtcModelConfig(model = paths.sttModel(lang).absolutePath),
            tokens = paths.sttTokens(lang).absolutePath,
            numThreads = NUM_THREADS,
            debug = false,
            provider = "cpu",
        )
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0.0f),
            modelConfig = modelConfig,
            decodingMethod = "greedy_search",
        )

        val start = System.nanoTime()
        recognizer = OfflineRecognizer(assetManager = null, config = config)
        loadedLanguage = lang
        return (System.nanoTime() - start) / 1_000_000
    }

    /** Transcribes 16 kHz mono float samples in [-1, 1]. */
    @Synchronized
    fun transcribe(samples16kMono: FloatArray): String {
        val active = recognizer ?: throw IllegalStateException("Speech model is not loaded")
        val stream = active.createStream()
        try {
            stream.acceptWaveform(samples16kMono, SAMPLE_RATE)
            active.decode(stream)
            return active.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    @Synchronized
    fun release() {
        try {
            recognizer?.release()
        } catch (_: Throwable) {
        } finally {
            recognizer = null
            loadedLanguage = null
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val NUM_THREADS = 4
    }
}
