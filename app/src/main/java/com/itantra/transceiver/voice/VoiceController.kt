package com.itantra.transceiver.voice

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Glue between the microphone, offline speech models and the existing Bluetooth transport.
 *
 *   Phone A:  hold-to-talk -> AudioRecorder -> SttEngine -> "V1|hi|MSG|<text>" -> transport.sendMessage
 *   Phone B:  transport.onMessageReceived -> VoiceProtocol.decode -> TtsManager -> AudioPlayer
 *
 * Only text crosses Bluetooth, never audio.
 */
class VoiceController(context: Context) {

    enum class Phase(val label: String) {
        IDLE("Ready"),
        RECORDING("Listening... release to send"),
        TRANSCRIBING("Transcribing..."),
        SENDING("Sending..."),
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val paths = VoiceModelPaths(appContext)
    private val recorder = AudioRecorder()
    private val player = AudioPlayer()
    private val stt = SttEngine(paths)
    private val tts = TtsManager(appContext, paths, player)

    // ---- UI state -------------------------------------------------------------------------------
    var language by mutableStateOf(VoiceLanguage.HINDI)
        private set
    var phase by mutableStateOf(Phase.IDLE)
        private set
    var isSynthesizing by mutableStateOf(false)
        private set
    var lastHeard by mutableStateOf("")
        private set
    var downloadStatus by mutableStateOf<String?>(null)
        private set
    var modelStatus by mutableStateOf<List<String>>(emptyList())
        private set
    val log = mutableStateListOf<String>()

    // ---- Wiring provided by MainActivity --------------------------------------------------------
    var sender: ((String) -> Unit)? = null
    var isConnected: () -> Boolean = { false }

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    init {
        // Load the default TTS voice once at startup so the first incoming message avoids model-load delay.
        scope.launch {
            runCatching {
                val loadMs = tts.preload(language)
                if (loadMs > 0) {
                    addLog("Preloaded ${language.engineLabel} (${language.displayName}) in $loadMs ms")
                }
            }
        }
    }

    // ---- Public actions -------------------------------------------------------------------------

    fun refreshModelStatus() {
        modelStatus = VoiceLanguage.entries.map { lang ->
            val input = when {
                !lang.sttSupported -> "speech input: n/a (type instead)"
                paths.sttReady(lang) -> "speech input: ready"
                else -> "speech input: MODEL MISSING"
            }
            val output = if (paths.piperReady(lang)) {
                "voice output: ${lang.engineLabel} (offline)"
            } else {
                "voice output: Android voice (fallback)"
            }
            "${lang.displayName}: $input | $output"
        }
    }

    fun selectLanguage(lang: VoiceLanguage) {
        language = lang
        refreshModelStatus()
        scope.launch {
            runCatching {
                val loadMs = tts.preload(lang)
                if (loadMs > 0) {
                    addLog("Loaded ${lang.engineLabel} (${lang.displayName}) in $loadMs ms")
                }
            }
        }
    }

    /** Called when the push-to-talk button is pressed. The UI must hold RECORD_AUDIO permission. */
    fun startTalking(): Boolean {
        if (phase != Phase.IDLE) return false
        val lang = language
        if (!lang.sttSupported) {
            addLog("Speech input is not available for ${lang.displayName}. Type the message instead.")
            return false
        }
        if (!paths.sttReady(lang)) {
            addLog("${lang.displayName} speech model is missing. Tap Download below, or run scripts/fetch_models.py.")
            return false
        }
        tts.stopPlayback() // do not record our own speaker output
        if (!recorder.start()) {
            val detail = recorder.lastError ?: "Could not open the microphone."
            addLog("Mic error: $detail")
            return false
        }
        phase = Phase.RECORDING
        return true
    }

    /** Called when the push-to-talk button is released. */
    fun stopAndSend() {
        if (phase != Phase.RECORDING) return
        val lang = language
        phase = Phase.TRANSCRIBING
        scope.launch {
            try {
                val samples = recorder.stop()
                val audioSec = samples.size / AudioRecorder.SAMPLE_RATE.toFloat()
                if (samples.size < AudioRecorder.SAMPLE_RATE / 3) {
                    addLog(
                        String.format(
                            Locale.US,
                            "Too short (%.2f s captured). Hold the button while speaking.",
                            audioSec
                        )
                    )
                    return@launch
                }
                var peak = 0f
                for (s in samples) {
                    val a = kotlin.math.abs(s)
                    if (a > peak) peak = a
                }
                Log.i(TAG, String.format(Locale.US, "Captured %.2f s, peak=%.3f, lang=%s", audioSec, peak, lang.code))
                val loadMs = stt.ensureLoaded(lang)
                val start = System.nanoTime()
                val text = stt.transcribe(samples)
                val sttMs = (System.nanoTime() - start) / 1_000_000
                mainHandler.post { lastHeard = text }
                if (text.isBlank()) {
                    addLog(
                        String.format(
                            Locale.US,
                            "Nothing recognised (%.1f s, peak %.2f). Try speaking louder/closer.",
                            audioSec, peak
                        )
                    )
                    return@launch
                }
                val loadNote = if (loadMs > 0) " (+ model load $loadMs ms)" else ""
                addLog(
                    String.format(Locale.US, "STT %d ms for %.1f s of audio%s: \"%s\"", sttMs, audioSec, loadNote, text)
                )
                mainHandler.post { phase = Phase.SENDING }
                sendLine(text, lang, VoiceProtocol.Kind.MSG)
            } catch (t: Throwable) {
                Log.e(TAG, "Speech recognition failed", t)
                addLog("Speech recognition failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                mainHandler.post { phase = Phase.IDLE }
            }
        }
    }

    /** Sends typed text (also the fallback when speech input is unavailable or noisy). */
    fun sendTyped(text: String) {
        if (text.isBlank()) return
        val lang = language
        scope.launch { sendLine(text, lang, VoiceProtocol.Kind.MSG) }
    }

    fun sendSos() {
        val lang = language
        scope.launch { sendLine(lang.sosText, lang, VoiceProtocol.Kind.SOS) }
    }

    /**
     * Feed every line received from the Bluetooth transport here. Returns true if it was a voice message
     * (so the caller can keep it out of the plain chat list). Safe to call on the main thread.
     */
    fun onIncoming(line: String): Boolean {
        if (!VoiceProtocol.isVoiceLine(line)) return false
        val message = VoiceProtocol.decode(line)
        if (message == null) {
            addLog("Received a malformed voice message.")
            return true
        }
        val urgent = message.kind == VoiceProtocol.Kind.SOS
        val text = message.text.ifBlank { message.language.sosText }
        addLog(
            if (urgent) "SOS received: \"$text\""
            else "Received (${message.language.displayName}): \"$text\""
        )
        scope.launch {
            mainHandler.post { isSynthesizing = true }
            try {
                if (urgent) raiseAlert()
                val result = tts.speak(text, message.language, urgent)
                if (result.audioSeconds > 0f) {
                    val loadNote = if (result.loadMs > 0) " (+ ${result.loadMs} ms load)" else ""
                    addLog(
                        String.format(
                            Locale.US,
                            "%s: first audio in %d ms%s, %.1f s of speech synthesized in %d ms",
                            result.engine, result.firstAudioMs, loadNote, result.audioSeconds, result.synthesisMs
                        )
                    )
                } else {
                    addLog("Speaking with ${result.engine}")
                }
            } catch (t: Throwable) {
                addLog("Could not speak the message: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                mainHandler.post { isSynthesizing = false }
            }
        }
        return true
    }

    fun stopSpeaking() = tts.stopPlayback()

    /** Frees the large speech models (about 600 MB for STT plus 250-300 MB per voice). */
    fun freeMemory() {
        scope.launch {
            stt.release()
            tts.releaseVoices()
            addLog("Models unloaded from memory.")
        }
    }

    fun downloadSttModel(lang: VoiceLanguage) {
        if (downloadStatus != null || !lang.sttSupported) return
        downloadStatus = "Downloading ${lang.displayName} speech model... 0%"
        scope.launch {
            try {
                ModelDownloader.downloadStt(paths, lang) { percent ->
                    mainHandler.post { downloadStatus = "Downloading ${lang.displayName} speech model... $percent%" }
                }
                addLog("${lang.displayName} speech model downloaded.")
            } catch (t: Throwable) {
                addLog("Download failed: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                mainHandler.post {
                    downloadStatus = null
                    refreshModelStatus()
                }
            }
        }
    }

    fun shutdown() {
        scope.cancel()
        recorder.stop()
        stt.release()
        tts.shutdown()
        player.shutdown()
    }

    // ---- Internals ------------------------------------------------------------------------------

    private fun sendLine(text: String, lang: VoiceLanguage, kind: VoiceProtocol.Kind) {
        val line = VoiceProtocol.encode(VoiceProtocol.VoiceMessage(lang, kind, text))
        val send = sender
        if (send == null || !isConnected()) {
            addLog("Not connected. On the Transceiver tab: START RECEIVER on one phone, then connect from the other.")
            return
        }
        send(line)
        val bytes = line.toByteArray(Charsets.UTF_8).size
        addLog(
            if (kind == VoiceProtocol.Kind.SOS) "SOS sent ($bytes bytes over Bluetooth)"
            else "Sent $bytes bytes over Bluetooth"
        )
    }

    /** Loud alarm tone plus vibration for SOS messages. Runs on a background thread. */
    private fun raiseAlert() {
        try {
            @Suppress("DEPRECATION")
            val vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            val pattern = longArrayOf(0, 400, 200, 400, 200, 400)
            if (vibrator != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(pattern, -1)
                }
            }
        } catch (_: Throwable) {
        }
        try {
            val tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            tone.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 1500)
            Thread.sleep(1600)
            tone.release()
        } catch (_: Throwable) {
        }
    }

    private fun addLog(message: String) {
        Log.i(TAG, message)
        val stamped = "${timeFormat.format(Date())}  $message"
        mainHandler.post {
            log.add(0, stamped)
            if (log.size > MAX_LOG_LINES) log.removeAt(log.lastIndex)
        }
    }

    companion object {
        private const val TAG = "iTantraVoice"
        private const val MAX_LOG_LINES = 60
    }
}
