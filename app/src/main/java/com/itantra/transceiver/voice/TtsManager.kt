package com.itantra.transceiver.voice

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Offline text-to-speech.
 *
 *  1. Preferred: Piper VITS voices through sherpa-onnx (benchmarked: RTF ~0.26 English, ~0.34 Hindi on a
 *     Redmi 12 5G with 2 threads). Text is split into sentences; each sentence is queued for playback as
 *     soon as it is synthesized.
 *  2. Fallback: Android's built-in TextToSpeech, if the Piper voice for that language is not on the phone.
 *
 * All methods that synthesize are blocking: call them from a background thread.
 */
class TtsManager(
    context: Context,
    private val paths: VoiceModelPaths,
    private val player: AudioPlayer,
) {
    data class Result(
        val engine: String,
        val firstAudioMs: Long,
        val synthesisMs: Long,
        val audioSeconds: Float,
    )

    private val appContext = context.applicationContext
    private val piperLock = Any()
    private val piperCache = LinkedHashMap<VoiceLanguage, OfflineTts>()

    private val systemLock = Any()
    private var systemTts: TextToSpeech? = null
    private var systemReady = false
    private val systemInit = CountDownLatch(1)

    fun usesPiper(lang: VoiceLanguage): Boolean = paths.piperReady(lang)

    /** Loads the Piper voice for [lang] ahead of time so the first spoken message is not delayed. */
    fun preload(lang: VoiceLanguage) {
        if (paths.piperReady(lang)) synchronized(piperLock) { loadPiper(lang) }
    }

    fun speak(text: String, lang: VoiceLanguage, urgent: Boolean): Result {
        val chunks = TextNormalizer.splitForTts(text)
        require(chunks.isNotEmpty()) { "Nothing to speak" }
        return if (paths.piperReady(lang)) {
            synchronized(piperLock) { speakPiper(chunks, lang, urgent) }
        } else {
            speakWithSystemVoice(chunks.joinToString(" "), lang, urgent)
        }
    }

    fun stopPlayback() {
        player.stop()
        synchronized(systemLock) { systemTts?.stop() }
    }

    /** Frees native memory held by Piper voices (the Android system engine is kept). */
    fun releaseVoices() {
        synchronized(piperLock) {
            piperCache.values.forEach { runCatching { it.release() } }
            piperCache.clear()
        }
    }

    fun shutdown() {
        releaseVoices()
        synchronized(systemLock) {
            systemTts?.shutdown()
            systemTts = null
        }
    }

    // ---- Piper via sherpa-onnx ------------------------------------------------------------------

    private fun loadPiper(lang: VoiceLanguage): OfflineTts {
        piperCache[lang]?.let { return it }
        // Keep at most two voices resident to bound memory (each is roughly 250-300 MB of RAM).
        while (piperCache.size >= MAX_RESIDENT_VOICES) {
            val oldest = piperCache.keys.first()
            runCatching { piperCache.remove(oldest)?.release() }
        }
        val onnx = paths.piperOnnx(lang) ?: throw IllegalStateException("Piper model file not found")
        val vits = OfflineTtsVitsModelConfig(
            model = onnx.absolutePath,
            tokens = paths.piperTokens(lang).absolutePath,
            dataDir = paths.piperDataDir(lang).absolutePath,
        )
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = vits,
                numThreads = TTS_THREADS, // 2 threads was fastest in the benchmark
                debug = false,
                provider = "cpu",
            ),
        )
        val tts = OfflineTts(assetManager = null, config = config)
        piperCache[lang] = tts
        return tts
    }

    private fun speakPiper(chunks: List<String>, lang: VoiceLanguage, urgent: Boolean): Result {
        val tts = loadPiper(lang)
        val start = System.nanoTime()
        var firstAudioMs = -1L
        var totalSamples = 0L
        var sampleRate = 22_050
        for (chunk in chunks) {
            val audio = tts.generate(chunk, 0, 1.0f)
            if (firstAudioMs < 0) firstAudioMs = (System.nanoTime() - start) / 1_000_000
            sampleRate = audio.sampleRate
            totalSamples += audio.samples.size
            player.enqueue(audio.samples, audio.sampleRate, urgent)
        }
        val synthMs = (System.nanoTime() - start) / 1_000_000
        return Result("Piper (${lang.displayName})", firstAudioMs, synthMs, totalSamples / sampleRate.toFloat())
    }

    // ---- Android system TextToSpeech fallback ---------------------------------------------------

    private fun ensureSystemTts(): TextToSpeech {
        synchronized(systemLock) {
            if (systemTts == null) {
                systemTts = TextToSpeech(appContext) { status ->
                    systemReady = status == TextToSpeech.SUCCESS
                    systemInit.countDown()
                }
            }
        }
        if (!systemInit.await(5, TimeUnit.SECONDS) || !systemReady) {
            throw IllegalStateException("The Android text-to-speech engine is not available on this phone")
        }
        return systemTts!!
    }

    private fun speakWithSystemVoice(text: String, lang: VoiceLanguage, urgent: Boolean): Result {
        val engine = ensureSystemTts()
        val locale = Locale.forLanguageTag(lang.localeTag)
        val availability = engine.isLanguageAvailable(locale)
        if (availability == TextToSpeech.LANG_MISSING_DATA || availability == TextToSpeech.LANG_NOT_SUPPORTED) {
            throw IllegalStateException(
                "No ${lang.displayName} voice is installed. Add the Piper voice (see docs/RUNNING.md) " +
                    "or install one in Android Settings > Text-to-speech."
            )
        }
        engine.setLanguage(locale)
        val params = Bundle().apply {
            putInt(
                TextToSpeech.Engine.KEY_PARAM_STREAM,
                if (urgent) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
            )
        }
        engine.speak(text, TextToSpeech.QUEUE_ADD, params, "itantra-${System.nanoTime()}")
        return Result("Android system voice (${lang.displayName})", 0L, 0L, 0f)
    }

    companion object {
        private const val TTS_THREADS = 2
        private const val MAX_RESIDENT_VOICES = 2
    }
}
