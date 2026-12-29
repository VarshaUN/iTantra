package com.itantra.transceiver.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Glue between the microphone, offline speech models, Bluetooth transport, and benchmark CSV logger.
 *
 *   Phone A: hold-to-talk -> AudioRecorder -> SttEngine -> "V2|id|hi|MSG|sender|crc|<text>" -> transport
 *   Phone B: transport -> VoiceProtocol.decode -> verify CRC32 -> send V2ACK -> TtsManager -> AudioPlayer
 *
 * Only UTF-8 text crosses Bluetooth, never audio.
 */
class VoiceController(context: Context) {

    enum class Phase(val label: String) {
        IDLE("Ready"),
        RECORDING("Listening... release to send"),
        TRANSCRIBING("Transcribing..."),
        SENDING("Sending..."),
    }

    data class SosAlert(
        val sender: String,
        val language: VoiceLanguage,
        val text: String,
        val timestamp: String,
        val crcOk: Boolean,
    )

    data class BenchmarkRow(
        val timestampUtc: String,
        val direction: String, // TX or RX
        val messageId: String,
        val transport: String,
        val language: String,
        val kind: String,
        val sender: String,
        val peer: String,
        val rssiDbm: Int?,
        val audioInSec: Float?,
        val micPeak: Float?,
        val sttLoadMs: Long?,
        val sttMs: Long?,
        val payloadBytes: Int?,
        val textChars: Int,
        val crcOk: Boolean,
        val ackStatus: String,
        val retries: Int,
        val rttMs: Double?,
        val ttsEngine: String,
        val ttsLoadMs: Long?,
        val firstAudioMs: Long?,
        val synthMs: Long?,
        val audioOutSec: Float?,
        val simLossPct: Int = 0,
    )

    private data class PendingTx(
        val messageId: String,
        val line: String,
        val kind: VoiceProtocol.Kind,
        val rowIndex: Int,
        val firstSentNanos: Long,
        var attempts: Int = 1,
        var timeoutRunnable: Runnable? = null,
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val paths = VoiceModelPaths(appContext)
    private val recorder = AudioRecorder()
    private val player = AudioPlayer()
    private val stt = SttEngine(paths)
    private val tts = TtsManager(appContext, paths, player)

    private val messageSeq = AtomicInteger(0)
    private val pendingTxMap = ConcurrentHashMap<String, PendingTx>()
    private val benchmarkLock = Any()
    private val benchmarkRows = ArrayList<BenchmarkRow>()
    private val lossRngLock = Any()
    private var lossRng = Random(LOSS_SEED)

    // ---- UI state -------------------------------------------------------------------------------
    var language by mutableStateOf(VoiceLanguage.HINDI)
        private set
    var senderName by mutableStateOf("")
        private set
    var simulatedLossPct by mutableStateOf(0)
        private set
    var includeGpsInSos by mutableStateOf(true)
        private set
    var phase by mutableStateOf(Phase.IDLE)
        private set
    var isSynthesizing by mutableStateOf(false)
        private set
    var lastHeard by mutableStateOf("")
        private set
    var activeSosAlert by mutableStateOf<SosAlert?>(null)
        private set
    var benchmarkCount by mutableStateOf(0)
        private set
    var downloadStatus by mutableStateOf<String?>(null)
        private set
    var modelStatus by mutableStateOf<List<String>>(emptyList())
        private set
    val log = mutableStateListOf<String>()

    // ---- Wiring provided by MainActivity --------------------------------------------------------
    var sender: ((String) -> Unit)? = null
    var isConnected: () -> Boolean = { false }
    var localDeviceName: () -> String = { "This Phone" }
    var transportLabel: () -> String = { "UNKNOWN" }
    var peerNameProvider: () -> String = { "" }
    var rssiProvider: () -> Int? = { null }

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val utcFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    init {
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

    fun updateSenderName(name: String) {
        senderName = name.take(VoiceProtocol.MAX_SENDER_CHARS)
    }

    fun effectiveSenderName(): String =
        VoiceProtocol.sanitizeSender(senderName.ifBlank { localDeviceName() })

    fun dismissSosAlert() {
        activeSosAlert = null
    }

    fun updateSimulatedLossPct(pct: Int) {
        val clamped = pct.coerceIn(0, 50)
        simulatedLossPct = clamped
        synchronized(lossRngLock) {
            lossRng = Random(LOSS_SEED)
        }
        addLog(
            if (clamped == 0) "Simulated RX packet loss: OFF (0%)"
            else "Simulated RX packet loss: $clamped% (seed=$LOSS_SEED)"
        )
    }

    fun setIncludeGps(enabled: Boolean) {
        includeGpsInSos = enabled
        addLog(if (enabled) "Offline GPS coordinates enabled for SOS (when available)." else "Offline GPS disabled for SOS.")
    }

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Reads the latest cached GNSS (GPS) fix with zero internet requirement; returns null indoors/unavailable. */
    @SuppressLint("MissingPermission")
    private fun getOfflineGpsTag(): String? {
        if (!includeGpsInSos || !hasLocationPermission()) return null
        return try {
            val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
                ?: return null
            String.format(Locale.US, "[GPS:%.5f,%.5f]", loc.latitude, loc.longitude)
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        }
    }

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
        tts.stopPlayback()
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
                    val a = abs(s)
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
                sendLine(
                    text = text,
                    lang = lang,
                    kind = VoiceProtocol.Kind.MSG,
                    audioInSec = audioSec,
                    micPeak = peak,
                    sttLoadMs = loadMs,
                    sttMs = sttMs,
                )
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
        scope.launch {
            sendLine(
                text = text,
                lang = lang,
                kind = VoiceProtocol.Kind.MSG,
                audioInSec = null,
                micPeak = null,
                sttLoadMs = null,
                sttMs = null,
            )
        }
    }

    fun sendSos() {
        val lang = language
        scope.launch {
            val gpsTag = getOfflineGpsTag()
            val sosBody = if (gpsTag != null) "${lang.sosText} $gpsTag" else lang.sosText
            if (gpsTag != null) addLog("Attached offline GPS fix to SOS: $gpsTag")
            sendLine(
                text = sosBody,
                lang = lang,
                kind = VoiceProtocol.Kind.SOS,
                audioInSec = null,
                micPeak = null,
                sttLoadMs = null,
                sttMs = null,
            )
        }
    }

    /**
     * Feed every line received from the Bluetooth transport here. Returns true if it was a voice or
     * voice-ACK line (so the caller keeps it out of the plain chat list). Safe on the main thread.
     */
    fun onIncoming(line: String): Boolean {
        if (!VoiceProtocol.isVoiceLine(line)) return false

        if (VoiceProtocol.isAckLine(line)) {
            handleIncomingAck(line)
            return true
        }

        val message = VoiceProtocol.decode(line)
        if (message == null) {
            addLog("Received a malformed voice message.")
            return true
        }

        val payloadBytes = line.toByteArray(Charsets.UTF_8).size
        val displaySender = message.sender.ifBlank { peerNameProvider().ifBlank { "Peer" } }
        val localReceiver = effectiveSenderName()
        val lossPct = simulatedLossPct

        // Controlled RX packet-loss injection (V2 data frames only, deterministic seed) for real-link ARQ tests.
        if (lossPct > 0 && message.version == 2 && message.messageId.isNotBlank()) {
            val dropped = synchronized(lossRngLock) { lossRng.nextInt(100) < lossPct }
            if (dropped) {
                addLog("SIM_DROP ($lossPct%) from $displaySender [${message.messageId}] — no ACK sent")
                addBenchmarkRow(
                    BenchmarkRow(
                        timestampUtc = nowUtc(),
                        direction = "RX",
                        messageId = message.messageId,
                        transport = transportLabel(),
                        language = message.language.code,
                        kind = message.kind.name,
                        sender = displaySender,
                        peer = localReceiver,
                        rssiDbm = rssiProvider(),
                        audioInSec = null,
                        micPeak = null,
                        sttLoadMs = null,
                        sttMs = null,
                        payloadBytes = payloadBytes,
                        textChars = message.text.length,
                        crcOk = message.crcOk,
                        ackStatus = "SIM_DROP",
                        retries = 0,
                        rttMs = null,
                        ttsEngine = "",
                        ttsLoadMs = null,
                        firstAudioMs = null,
                        synthMs = null,
                        audioOutSec = null,
                        simLossPct = lossPct,
                    )
                )
                return true
            }
        }

        // Always send ACK/NACK for V2 frames.
        if (message.version == 2 && message.messageId.isNotBlank()) {
            val ackStatus = if (message.crcOk) VoiceProtocol.ACK_OK else VoiceProtocol.ACK_BAD_CRC
            val ackLine = VoiceProtocol.encodeAck(VoiceProtocol.VoiceAck(message.messageId, ackStatus, localReceiver))
            sender?.invoke(ackLine)
        }

        if (!message.crcOk) {
            addLog("CRC mismatch from $displaySender [${message.messageId}] — requested retry")
            addBenchmarkRow(
                BenchmarkRow(
                    timestampUtc = nowUtc(),
                    direction = "RX",
                    messageId = message.messageId,
                    transport = transportLabel(),
                    language = message.language.code,
                    kind = message.kind.name,
                    sender = displaySender,
                    peer = localReceiver,
                    rssiDbm = rssiProvider(),
                    audioInSec = null,
                    micPeak = null,
                    sttLoadMs = null,
                    sttMs = null,
                    payloadBytes = payloadBytes,
                    textChars = message.text.length,
                    crcOk = false,
                    ackStatus = "BADCRC_REJECTED",
                    retries = 0,
                    rttMs = null,
                    ttsEngine = "",
                    ttsLoadMs = null,
                    firstAudioMs = null,
                    synthMs = null,
                    audioOutSec = null,
                    simLossPct = lossPct,
                )
            )
            return true
        }

        val urgent = message.kind == VoiceProtocol.Kind.SOS
        val text = message.text.ifBlank { message.language.sosText }
        val ackTag = if (message.version == 2) " [CRC OK, ACK sent]" else " [legacy V1]"
        addLog(
            if (urgent) "SOS from $displaySender: \"$text\"$ackTag"
            else "From $displaySender (${message.language.displayName}): \"$text\"$ackTag"
        )
        if (urgent) {
            val localTime = timeFormat.format(Date())
            mainHandler.post {
                activeSosAlert = SosAlert(
                    sender = displaySender,
                    language = message.language,
                    text = text,
                    timestamp = localTime,
                    crcOk = message.crcOk,
                )
            }
        }

        scope.launch {
            mainHandler.post { isSynthesizing = true }
            val savedAlarmVol = if (urgent) boostAlarmVolumeToMax() else null
            try {
                if (urgent) raiseAlert()
                val hasGpsTag = text.contains("[GPS:")
                val speechBody = if (hasGpsTag) text.replace(Regex("\\s*\\[GPS:[^\\]]*]"), "").trim() else text
                val spokenText = if (urgent && message.language == VoiceLanguage.ENGLISH && message.sender.isNotBlank()) {
                    val locSuffix = if (hasGpsTag) " Location attached." else ""
                    "SOS from ${message.sender}. $speechBody$locSuffix"
                } else {
                    speechBody
                }
                val result = tts.speak(spokenText, message.language, urgent)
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
                addBenchmarkRow(
                    BenchmarkRow(
                        timestampUtc = nowUtc(),
                        direction = "RX",
                        messageId = message.messageId.ifBlank { "v1" },
                        transport = transportLabel(),
                        language = message.language.code,
                        kind = message.kind.name,
                        sender = displaySender,
                        peer = localReceiver,
                        rssiDbm = rssiProvider(),
                        audioInSec = null,
                        micPeak = null,
                        sttLoadMs = null,
                        sttMs = null,
                        payloadBytes = payloadBytes,
                        textChars = text.length,
                        crcOk = true,
                        ackStatus = if (message.version == 2) "ACK_SENT" else "LEGACY_V1",
                        retries = 0,
                        rttMs = null,
                        ttsEngine = result.engine,
                        ttsLoadMs = result.loadMs,
                        firstAudioMs = result.firstAudioMs,
                        synthMs = result.synthesisMs,
                        audioOutSec = result.audioSeconds,
                        simLossPct = lossPct,
                    )
                )
            } catch (t: Throwable) {
                Log.e(TAG, "TTS playback failed", t)
                addLog("Could not speak the message: ${t.message ?: t.javaClass.simpleName}")
            } finally {
                if (savedAlarmVol != null) restoreAlarmVolume(savedAlarmVol)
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

    fun buildBenchmarkCsv(): String {
        val sb = StringBuilder()
        sb.appendLine(
            "timestamp_utc,direction,msg_id,transport,language,kind,sender,peer,rssi_dbm," +
                "audio_in_sec,mic_peak,stt_load_ms,stt_ms,raw_pcm_bytes,codec2_1200bps_bytes," +
                "payload_bytes,ratio_vs_pcm,ratio_vs_codec2,text_chars,crc_ok," +
                "ack_status,retries,rtt_ms,tts_engine,tts_load_ms,first_audio_ms,synth_ms,audio_out_sec,sim_loss_pct"
        )
        val snapshot = synchronized(benchmarkLock) { ArrayList(benchmarkRows) }
        for (r in snapshot) {
            val rawPcm = r.audioInSec?.let { VoiceProtocol.rawPcmBytes(it) }
            val codec2 = r.audioInSec?.let { VoiceProtocol.codec2Bytes(it) }
            val ratioPcm = if (rawPcm != null && r.payloadBytes != null) VoiceProtocol.compressionRatio(rawPcm, r.payloadBytes) else null
            val ratioCodec2 = if (codec2 != null && r.payloadBytes != null) VoiceProtocol.compressionRatio(codec2, r.payloadBytes) else null
            sb.append(VoiceProtocol.csvEscape(r.timestampUtc)).append(',')
            sb.append(r.direction).append(',')
            sb.append(VoiceProtocol.csvEscape(r.messageId)).append(',')
            sb.append(VoiceProtocol.csvEscape(r.transport)).append(',')
            sb.append(r.language).append(',')
            sb.append(r.kind).append(',')
            sb.append(VoiceProtocol.csvEscape(r.sender)).append(',')
            sb.append(VoiceProtocol.csvEscape(r.peer)).append(',')
            sb.append(r.rssiDbm?.toString() ?: "").append(',')
            sb.append(r.audioInSec?.let { String.format(Locale.US, "%.2f", it) } ?: "").append(',')
            sb.append(r.micPeak?.let { String.format(Locale.US, "%.3f", it) } ?: "").append(',')
            sb.append(r.sttLoadMs?.toString() ?: "").append(',')
            sb.append(r.sttMs?.toString() ?: "").append(',')
            sb.append(rawPcm?.toString() ?: "").append(',')
            sb.append(codec2?.toString() ?: "").append(',')
            sb.append(r.payloadBytes?.toString() ?: "").append(',')
            sb.append(ratioPcm?.let { String.format(Locale.US, "%.1f", it) } ?: "").append(',')
            sb.append(ratioCodec2?.let { String.format(Locale.US, "%.2f", it) } ?: "").append(',')
            sb.append(r.textChars).append(',')
            sb.append(r.crcOk).append(',')
            sb.append(VoiceProtocol.csvEscape(r.ackStatus)).append(',')
            sb.append(r.retries).append(',')
            sb.append(r.rttMs?.let { String.format(Locale.US, "%.2f", it) } ?: "").append(',')
            sb.append(VoiceProtocol.csvEscape(r.ttsEngine)).append(',')
            sb.append(r.ttsLoadMs?.toString() ?: "").append(',')
            sb.append(r.firstAudioMs?.toString() ?: "").append(',')
            sb.append(r.synthMs?.toString() ?: "").append(',')
            sb.append(r.audioOutSec?.let { String.format(Locale.US, "%.2f", it) } ?: "").append(',')
            sb.append(r.simLossPct)
            sb.appendLine()
        }
        return sb.toString()
    }

    fun clearBenchmarks() {
        synchronized(benchmarkLock) {
            benchmarkRows.clear()
        }
        mainHandler.post { benchmarkCount = 0 }
        addLog("Voice benchmark CSV buffer cleared.")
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
        for (entry in pendingTxMap.values) {
            entry.timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        }
        pendingTxMap.clear()
        scope.cancel()
        recorder.stop()
        stt.release()
        tts.shutdown()
        player.shutdown()
    }

    // ---- Internals ------------------------------------------------------------------------------

    private fun nextMessageId(): String {
        val seq = messageSeq.incrementAndGet() and 0xFFFF
        val tick = (System.currentTimeMillis() / 1000L) and 0xFFFF
        return String.format(Locale.US, "%04x%04x", tick, seq)
    }

    private fun sendLine(
        text: String,
        lang: VoiceLanguage,
        kind: VoiceProtocol.Kind,
        audioInSec: Float?,
        micPeak: Float?,
        sttLoadMs: Long?,
        sttMs: Long?,
    ) {
        val send = sender
        if (send == null || !isConnected()) {
            addLog("Not connected. On the Transceiver tab: START RECEIVER on one phone, then connect from the other.")
            return
        }
        val msgId = nextMessageId()
        val myName = effectiveSenderName()
        val line = VoiceProtocol.encode(
            VoiceProtocol.VoiceMessage(
                language = lang,
                kind = kind,
                text = text,
                messageId = msgId,
                sender = myName,
                version = 2,
            )
        )
        val bytes = line.toByteArray(Charsets.UTF_8).size
        val rowIndex = addBenchmarkRow(
            BenchmarkRow(
                timestampUtc = nowUtc(),
                direction = "TX",
                messageId = msgId,
                transport = transportLabel(),
                language = lang.code,
                kind = kind.name,
                sender = myName,
                peer = peerNameProvider(),
                rssiDbm = rssiProvider(),
                audioInSec = audioInSec,
                micPeak = micPeak,
                sttLoadMs = sttLoadMs,
                sttMs = sttMs,
                payloadBytes = bytes,
                textChars = VoiceProtocol.sanitize(text).length,
                crcOk = true,
                ackStatus = "PENDING",
                retries = 0,
                rttMs = null,
                ttsEngine = "",
                ttsLoadMs = null,
                firstAudioMs = null,
                synthMs = null,
                audioOutSec = null,
            )
        )

        val pending = PendingTx(
            messageId = msgId,
            line = line,
            kind = kind,
            rowIndex = rowIndex,
            firstSentNanos = SystemClock.elapsedRealtimeNanos(),
        )
        pendingTxMap[msgId] = pending
        send(line)
        scheduleAckTimeout(pending)
        addLog(
            if (kind == VoiceProtocol.Kind.SOS) "SOS sent as $myName [$msgId] ($bytes B, awaiting ACK)"
            else "Sent [$msgId] ($bytes B, awaiting ACK)"
        )
    }

    private fun scheduleAckTimeout(pending: PendingTx) {
        val runnable = Runnable { handleAckTimeoutOrBadCrc(pending.messageId, badCrc = false) }
        pending.timeoutRunnable = runnable
        mainHandler.postDelayed(runnable, ACK_TIMEOUT_MS)
    }

    private fun handleIncomingAck(line: String) {
        val ack = VoiceProtocol.decodeAck(line) ?: return
        val pending = pendingTxMap[ack.messageId] ?: return
        if (ack.ok) {
            pendingTxMap.remove(ack.messageId)
            pending.timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            val rttMs = (SystemClock.elapsedRealtimeNanos() - pending.firstSentNanos) / 1_000_000.0
            val retries = (pending.attempts - 1).coerceAtLeast(0)
            updateBenchmarkRow(pending.rowIndex) {
                it.copy(peer = ack.receiver, ackStatus = "ACKED", retries = retries, rttMs = rttMs)
            }
            val label = if (pending.kind == VoiceProtocol.Kind.SOS) "SOS ACK" else "ACK"
            addLog(
                String.format(
                    Locale.US,
                    "%s from %s [%s]: %.1f ms (retries=%d)",
                    label, ack.receiver, ack.messageId, rttMs, retries
                )
            )
        } else {
            pending.timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            handleAckTimeoutOrBadCrc(ack.messageId, badCrc = true)
        }
    }

    private fun handleAckTimeoutOrBadCrc(msgId: String, badCrc: Boolean) {
        val pending = pendingTxMap[msgId] ?: return
        val maxAttempts = MAX_RETRIES + 1
        if (pending.attempts < maxAttempts && isConnected()) {
            pending.attempts++
            val retries = pending.attempts - 1
            updateBenchmarkRow(pending.rowIndex) {
                it.copy(ackStatus = if (badCrc) "RETRY_BADCRC" else "RETRY_TIMEOUT", retries = retries)
            }
            val reason = if (badCrc) "bad CRC" else "timeout"
            addLog("Retrying [$msgId] after $reason (attempt ${pending.attempts}/$maxAttempts)")
            sender?.invoke(pending.line)
            scheduleAckTimeout(pending)
        } else {
            pendingTxMap.remove(msgId)
            val retries = (pending.attempts - 1).coerceAtLeast(0)
            val status = if (badCrc) "FAILED_BADCRC" else "TIMEOUT"
            updateBenchmarkRow(pending.rowIndex) {
                it.copy(ackStatus = status, retries = retries)
            }
            addLog("Delivery failed [$msgId]: $status after ${pending.attempts} attempt(s)")
        }
    }

    private fun addBenchmarkRow(row: BenchmarkRow): Int {
        val idx: Int
        val size: Int
        synchronized(benchmarkLock) {
            idx = benchmarkRows.size
            benchmarkRows.add(row)
            size = benchmarkRows.size
        }
        mainHandler.post { benchmarkCount = size }
        return idx
    }

    private fun updateBenchmarkRow(index: Int, transform: (BenchmarkRow) -> BenchmarkRow) {
        synchronized(benchmarkLock) {
            if (index in benchmarkRows.indices) {
                benchmarkRows[index] = transform(benchmarkRows[index])
            }
        }
    }

    private fun nowUtc(): String = synchronized(utcFormat) { utcFormat.format(Date()) }

    private fun boostAlarmVolumeToMax(): Int? {
        return try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
            val current = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            if (current < max) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, max, 0)
                Log.i(TAG, "SOS priority override: boosted STREAM_ALARM $current -> $max")
                current
            } else {
                null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not boost alarm volume: ${t.message}")
            null
        }
    }

    private fun restoreAlarmVolume(previousVolume: Int) {
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.setStreamVolume(AudioManager.STREAM_ALARM, previousVolume, 0)
            Log.i(TAG, "Restored STREAM_ALARM volume to $previousVolume")
        } catch (_: Throwable) {
        }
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
        private const val ACK_TIMEOUT_MS = 3_000L
        private const val MAX_RETRIES = 2
        private const val LOSS_SEED = 42L
    }
}
