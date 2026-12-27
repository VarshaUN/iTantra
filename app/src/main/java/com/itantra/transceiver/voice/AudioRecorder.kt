package com.itantra.transceiver.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/** Push-to-talk microphone capture: 16 kHz, mono, 16-bit PCM, up to [MAX_SECONDS]. */
class AudioRecorder {

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var recording = false
    @Volatile var lastError: String? = null
        private set

    private val pcm = ShortArray(SAMPLE_RATE * MAX_SECONDS)
    private var length = 0

    @SuppressLint("MissingPermission") // The UI requests RECORD_AUDIO before calling start().
    @Synchronized
    fun start(): Boolean {
        if (recording) {
            lastError = "Already recording"
            return false
        }
        lastError = null
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) {
            lastError = "Microphone does not support 16 kHz mono PCM (minBuffer=$minBuffer)"
            Log.e(TAG, lastError!!)
            return false
        }
        val bufferSize = maxOf(minBuffer * 4, SAMPLE_RATE)

        // Try VOICE_RECOGNITION first, then fall back to plain MIC on devices/ROMs that block it.
        var rec: AudioRecord? = null
        var chosenSource = MediaRecorder.AudioSource.VOICE_RECOGNITION
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            val candidate = try {
                AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord init failed for source=$source: ${e.message}")
                null
            }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                rec = candidate
                chosenSource = source
                break
            }
            candidate?.release()
        }
        if (rec == null) {
            lastError = "AudioRecord failed to initialize (mic busy or blocked by OS)"
            Log.e(TAG, lastError!!)
            return false
        }

        length = 0
        record = rec
        recording = true
        try {
            rec.startRecording()
        } catch (e: Exception) {
            lastError = "startRecording failed: ${e.message}"
            Log.e(TAG, lastError!!, e)
            recording = false
            rec.release()
            record = null
            return false
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            lastError = "Microphone did not enter recording state (state=${rec.recordingState}, source=$chosenSource)"
            Log.e(TAG, lastError!!)
            recording = false
            rec.release()
            record = null
            return false
        }
        Log.i(TAG, "Recording started (source=$chosenSource, buffer=$bufferSize bytes)")

        thread = Thread({
            val chunk = ShortArray(1024)
            while (recording && length < pcm.size) {
                val n = rec.read(chunk, 0, minOf(chunk.size, pcm.size - length))
                if (n < 0) {
                    Log.w(TAG, "AudioRecord.read returned $n")
                    break
                }
                if (n == 0) continue
                System.arraycopy(chunk, 0, pcm, length, n)
                length += n
            }
            Log.i(TAG, "Recording thread ended, captured $length samples")
        }, "itantra-mic").also { it.start() }
        return true
    }

    /** Stops capture and returns the audio as floats in [-1, 1] (empty if nothing was recorded). */
    @Synchronized
    fun stop(): FloatArray {
        val activeRecord = record
        val activeThread = thread
        if (!recording && activeRecord == null) return FloatArray(0)
        recording = false
        // Stop AudioRecord first so a blocked read() returns immediately before joining the thread.
        activeRecord?.let {
            try {
                it.stop()
            } catch (_: IllegalStateException) {
            }
        }
        activeThread?.join(1000)
        thread = null
        activeRecord?.let {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        record = null

        val n = length
        return FloatArray(n) { pcm[it] / 32768f }
    }

    fun isRecording(): Boolean = recording

    companion object {
        private const val TAG = "iTantraVoice"
        const val SAMPLE_RATE = 16_000
        const val MAX_SECONDS = 30
    }
}
