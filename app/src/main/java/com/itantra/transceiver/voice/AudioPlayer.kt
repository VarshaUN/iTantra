package com.itantra.transceiver.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * Plays synthesized speech chunks back-to-back on a single background thread, so the first sentence can
 * start playing while later sentences are still being synthesized.
 *
 * Urgent (SOS) audio uses USAGE_ALARM so it follows the alarm volume and is allowed through normal
 * Do-Not-Disturb "priority" settings on most phones. This is not a guarantee on every device/ROM.
 */
class AudioPlayer {

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "itantra-audio") }
    @Volatile private var generation = 0
    @Volatile private var currentTrack: AudioTrack? = null

    fun enqueue(samples: FloatArray, sampleRate: Int, urgent: Boolean) {
        if (samples.isEmpty()) return
        val gen = generation
        executor.execute {
            if (gen == generation) playBlocking(samples, sampleRate, urgent, gen)
        }
    }

    /** Drops queued audio and stops whatever is playing. */
    fun stop() {
        generation++
        try {
            currentTrack?.pause()
            currentTrack?.flush()
        } catch (_: IllegalStateException) {
        }
    }

    fun shutdown() {
        stop()
        executor.shutdownNow()
    }

    private fun playBlocking(samples: FloatArray, sampleRate: Int, urgent: Boolean, gen: Int) {
        val attributes = AudioAttributes.Builder()
            .setUsage(if (urgent) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer, 4096) * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Exception) {
            return
        }

        currentTrack = track
        try {
            track.play()
            var offset = 0
            while (offset < samples.size && gen == generation) {
                val toWrite = minOf(4096, samples.size - offset)
                val written = track.write(samples, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break
                offset += written
            }
            // Wait for the buffer to drain so consecutive chunks do not cut each other off.
            val deadline = SystemClock.elapsedRealtime() + samples.size * 1000L / sampleRate + 1500
            while (gen == generation &&
                track.playbackHeadPosition < samples.size &&
                SystemClock.elapsedRealtime() < deadline
            ) {
                Thread.sleep(15)
            }
            track.stop()
        } catch (_: Exception) {
        } finally {
            currentTrack = null
            track.release()
        }
    }
}
