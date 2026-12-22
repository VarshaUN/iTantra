package com.itantra.offlinesttbenchmark.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PcmAudioProcessorTest {

    @Test
    fun `downmixToMono averages stereo channels correctly`() {
        val stereo = floatArrayOf(0.8f, -0.2f, 0.4f, 0.4f, -0.6f, 0.0f)
        val mono = PcmAudioProcessor.downmixToMono(stereo, 2)

        assertEquals(3, mono.size)
        assertEquals(0.3f, mono[0], 1e-5f)
        assertEquals(0.4f, mono[1], 1e-5f)
        assertEquals(-0.3f, mono[2], 1e-5f)
    }

    @Test
    fun `resampleMono converts 48kHz to 16kHz preserving duration and sine wave`() {
        val srcRate = 48_000
        val freq = 440.0
        val input = FloatArray(srcRate) { i ->
            sin(2.0 * PI * freq * i / srcRate).toFloat() * 0.5f
        }

        val resampled = PcmAudioProcessor.resampleMono(input, srcRate, 16_000)

        assertEquals(16_000, resampled.size)
        // Verify signal energy is preserved (not zeroed or clipped)
        val rms = kotlin.math.sqrt(resampled.map { it * it }.average())
        assertTrue("Expected RMS near 0.35, got $rms", abs(rms - 0.3535) < 0.05)
    }

    @Test
    fun `encodeWav16kMono and parseWavBytes roundtrip preserves 16kHz mono PCM`() {
        val original = FloatArray(1600) { i ->
            sin(2.0 * PI * 300.0 * i / 16_000.0).toFloat() * 0.6f
        }
        val wavBytes = PcmAudioProcessor.encodeWav16kMono(original)
        assertTrue(PcmAudioProcessor.isWavHeader(wavBytes))

        val decoded = PcmAudioProcessor.parseWavBytes(wavBytes)
        assertEquals(16_000, decoded.sampleRate)
        assertEquals(1, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(1600, decoded.samples.size)

        val converted = PcmAudioProcessor.convertTo16kMono(decoded)
        assertFalse(converted.wasConverted)
        assertEquals(0.1, converted.durationSeconds, 1e-6)
        for (i in original.indices) {
            assertEquals(original[i], converted.samples16kMono[i], 1e-3f)
        }
    }

    @Test
    fun `convertTo16kMono marks 44_1kHz stereo as converted`() {
        val sr = 44_100
        val stereo = FloatArray(sr * 2) { 0.25f }
        val decoded = DecodedPcmAudio(
            samples = stereo,
            sampleRate = sr,
            channels = 2,
            bitsPerSample = 16,
            sourceFormat = "WAV (PCM 16-bit)",
        )
        val converted = PcmAudioProcessor.convertTo16kMono(decoded)

        assertTrue(converted.wasConverted)
        assertEquals(16_000, converted.samples16kMono.size)
        assertEquals(1.0, converted.durationSeconds, 1e-3)
    }
}
