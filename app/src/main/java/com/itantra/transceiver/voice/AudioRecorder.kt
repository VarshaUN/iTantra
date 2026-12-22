package com.itantra.transceiver.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

/** Push-to-talk microphone capture: 16 kHz, mono, 16-bit PCM, up to [MAX_SECONDS]. */
class AudioRecorder {

    private var record: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var recording = false

    private val pcm = ShortArray(SAMPLE_RATE * MAX_SECONDS)
    private var length = 0

    @SuppressLint("MissingPermission") // The UI requests RECORD_AUDIO before calling start().
    @Synchronized
    fun start(): Boolean {
        if (recording) return false
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return false

        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuffer * 2
            )
        } catch (_: Exception) {
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }

        length = 0
        record = rec
        recording = true
        rec.startRecording()

        thread = Thread({
            val chunk = ShortArray(1024)
            while (recording && length < pcm.size) {
                val n = rec.read(chunk, 0, minOf(chunk.size, pcm.size - length))
                if (n <= 0) break
                System.arraycopy(chunk, 0, pcm, length, n)
                length += n
            }
        }, "itantra-mic").also { it.start() }
        return true
    }

    /** Stops capture and returns the audio as floats in [-1, 1] (empty if nothing was recorded). */
    @Synchronized
    fun stop(): FloatArray {
        if (!recording && record == null) return FloatArray(0)
        recording = false
        thread?.join(1500)
        thread = null
        record?.let {
            try {
                it.stop()
            } catch (_: IllegalStateException) {
            }
            it.release()
        }
        record = null

        val n = length
        return FloatArray(n) { pcm[it] / 32768f }
    }

    fun isRecording(): Boolean = recording

    companion object {
        const val SAMPLE_RATE = 16_000
        const val MAX_SECONDS = 30
    }
}
