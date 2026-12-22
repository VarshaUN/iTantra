package com.itantra.offlinesttbenchmark.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

data class DecodedPcmAudio(
    val samples: FloatArray,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val sourceFormat: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedPcmAudio) return false
        return samples.contentEquals(other.samples) &&
            sampleRate == other.sampleRate &&
            channels == other.channels &&
            bitsPerSample == other.bitsPerSample &&
            sourceFormat == other.sourceFormat
    }

    override fun hashCode(): Int {
        var result = samples.contentHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channels
        result = 31 * result + bitsPerSample
        result = 31 * result + sourceFormat.hashCode()
        return result
    }
}

data class ConvertedAudioResult(
    val samples16kMono: FloatArray,
    val originalSampleRate: Int,
    val originalChannels: Int,
    val originalBitsPerSample: Int,
    val originalFormat: String,
    val durationSeconds: Double,
    val wasConverted: Boolean,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ConvertedAudioResult) return false
        return samples16kMono.contentEquals(other.samples16kMono) &&
            originalSampleRate == other.originalSampleRate &&
            originalChannels == other.originalChannels &&
            originalBitsPerSample == other.originalBitsPerSample &&
            originalFormat == other.originalFormat &&
            durationSeconds == other.durationSeconds &&
            wasConverted == other.wasConverted
    }

    override fun hashCode(): Int {
        var result = samples16kMono.contentHashCode()
        result = 31 * result + originalSampleRate
        result = 31 * result + originalChannels
        result = 31 * result + originalBitsPerSample
        result = 31 * result + originalFormat.hashCode()
        result = 31 * result + durationSeconds.hashCode()
        result = 31 * result + wasConverted.hashCode()
        return result
    }
}

object PcmAudioProcessor {
    const val TARGET_SAMPLE_RATE = 16_000
    const val TARGET_CHANNELS = 1

    fun isWavHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        return bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
    }

    /**
     * Parses uncompressed PCM (8/16/24/32-bit) or IEEE float (32-bit) WAV files.
     * Throws IllegalArgumentException for malformed or compressed WAV codecs.
     */
    fun parseWavBytes(bytes: ByteArray): DecodedPcmAudio {
        require(isWavHeader(bytes)) { "Not a valid RIFF/WAVE file" }

        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = -1
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataLength = 0

        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSizeUnsigned = buffer.getInt(pos + 4).toLong() and 0xFFFF_FFFFL
            val chunkStart = pos + 8
            val available = (bytes.size - chunkStart).toLong().coerceAtLeast(0L)
            val effectiveSize = min(chunkSizeUnsigned, available).toInt()

            when (chunkId) {
                "fmt " -> {
                    require(effectiveSize >= 16) { "Invalid WAV fmt chunk size: $effectiveSize" }
                    audioFormat = buffer.getShort(chunkStart).toInt() and 0xFFFF
                    channels = buffer.getShort(chunkStart + 2).toInt() and 0xFFFF
                    sampleRate = buffer.getInt(chunkStart + 4)
                    bitsPerSample = buffer.getShort(chunkStart + 14).toInt() and 0xFFFF
                    if (audioFormat == 0xFFFE && effectiveSize >= 40) {
                        // WAVE_FORMAT_EXTENSIBLE: subformat GUID first 2 bytes at offset 24
                        audioFormat = buffer.getShort(chunkStart + 24).toInt() and 0xFFFF
                    }
                }

                "data" -> {
                    dataOffset = chunkStart
                    dataLength = effectiveSize
                }
            }

            val paddedSize = chunkSizeUnsigned + (chunkSizeUnsigned and 1L)
            val nextPos = chunkStart.toLong() + paddedSize
            if (nextPos > Int.MAX_VALUE || nextPos <= pos) break
            pos = nextPos.toInt()
        }

        require(audioFormat == 1 || audioFormat == 3) {
            "Unsupported WAV format code $audioFormat (requires MediaCodec decoding)"
        }
        require(channels > 0 && sampleRate > 0 && bitsPerSample > 0) {
            "Invalid WAV fmt metadata: ch=$channels, sr=$sampleRate, bps=$bitsPerSample"
        }
        require(dataOffset >= 0 && dataLength > 0) { "WAV file has no audio data chunk" }

        val bytesPerSample = bitsPerSample / 8
        require(bytesPerSample in listOf(1, 2, 3, 4)) {
            "Unsupported WAV bit depth: $bitsPerSample"
        }

        val totalSamples = dataLength / bytesPerSample
        val samples = FloatArray(totalSamples)

        when {
            audioFormat == 1 && bitsPerSample == 8 -> {
                for (i in 0 until totalSamples) {
                    val u = bytes[dataOffset + i].toInt() and 0xFF
                    samples[i] = (u - 128) / 128.0f
                }
            }

            audioFormat == 1 && bitsPerSample == 16 -> {
                for (i in 0 until totalSamples) {
                    val s = buffer.getShort(dataOffset + i * 2)
                    samples[i] = s / 32768.0f
                }
            }

            audioFormat == 1 && bitsPerSample == 24 -> {
                for (i in 0 until totalSamples) {
                    val o = dataOffset + i * 3
                    val b0 = bytes[o].toInt() and 0xFF
                    val b1 = bytes[o + 1].toInt() and 0xFF
                    val b2 = bytes[o + 2].toInt()
                    val v = b0 or (b1 shl 8) or (b2 shl 16)
                    samples[i] = v / 8_388_608.0f
                }
            }

            audioFormat == 1 && bitsPerSample == 32 -> {
                for (i in 0 until totalSamples) {
                    val v = buffer.getInt(dataOffset + i * 4)
                    samples[i] = (v / 2_147_483_648.0).toFloat()
                }
            }

            audioFormat == 3 && bitsPerSample == 32 -> {
                for (i in 0 until totalSamples) {
                    samples[i] = buffer.getFloat(dataOffset + i * 4).coerceIn(-1.0f, 1.0f)
                }
            }

            else -> throw IllegalArgumentException(
                "Unsupported WAV encoding: format=$audioFormat, bits=$bitsPerSample",
            )
        }

        return DecodedPcmAudio(
            samples = samples,
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            sourceFormat = "WAV (PCM $bitsPerSample-bit)",
        )
    }

    fun downmixToMono(interleavedSamples: FloatArray, channels: Int): FloatArray {
        require(channels >= 1) { "Channel count must be >= 1, got $channels" }
        if (channels == 1) return interleavedSamples

        val frameCount = interleavedSamples.size / channels
        val mono = FloatArray(frameCount)
        val invChannels = 1.0f / channels
        for (frame in 0 until frameCount) {
            var sum = 0.0f
            val base = frame * channels
            for (ch in 0 until channels) {
                sum += interleavedSamples[base + ch]
            }
            mono[frame] = (sum * invChannels).coerceIn(-1.0f, 1.0f)
        }
        return mono
    }

    /**
     * Resamples mono audio from [srcRate] Hz to [dstRate] Hz.
     * Applies a Hamming-windowed sinc low-pass filter prior to linear interpolation when downsampling
     * to avoid aliasing distortion.
     */
    fun resampleMono(
        monoSamples: FloatArray,
        srcRate: Int,
        dstRate: Int = TARGET_SAMPLE_RATE,
    ): FloatArray {
        require(srcRate > 0 && dstRate > 0) { "Sample rates must be positive" }
        if (srcRate == dstRate || monoSamples.isEmpty()) return monoSamples

        val filtered = if (srcRate > dstRate) {
            applyLowPassFilter(monoSamples, cutoffHz = dstRate * 0.45, sampleRate = srcRate.toDouble())
        } else {
            monoSamples
        }

        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLength = ((filtered.size.toDouble() * dstRate) / srcRate).roundToInt().coerceAtLeast(1)
        val output = FloatArray(outLength)
        val lastIdx = filtered.size - 1

        for (i in 0 until outLength) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceAtMost(lastIdx)
            val frac = (srcPos - idx0).toFloat()
            output[i] = filtered[idx0] + (filtered[idx1] - filtered[idx0]) * frac
        }
        return output
    }

    private fun applyLowPassFilter(
        samples: FloatArray,
        cutoffHz: Double,
        sampleRate: Double,
        taps: Int = 31,
    ): FloatArray {
        if (samples.size < taps) return samples
        val half = taps / 2
        val fc = cutoffHz / sampleRate
        val kernel = FloatArray(taps)
        var sum = 0.0
        for (i in 0 until taps) {
            val n = i - half
            val sinc = if (n == 0) 2.0 * fc else kotlin.math.sin(2.0 * PI * fc * n) / (PI * n)
            val window = 0.54 - 0.46 * cos(2.0 * PI * i / (taps - 1))
            val w = sinc * window
            kernel[i] = w.toFloat()
            sum += w
        }
        val invSum = (1.0 / sum).toFloat()
        for (i in kernel.indices) {
            kernel[i] *= invSum
        }

        val out = FloatArray(samples.size)
        val last = samples.size - 1
        for (i in samples.indices) {
            var acc = 0.0f
            for (k in 0 until taps) {
                val idx = (i + k - half).coerceIn(0, last)
                acc += samples[idx] * kernel[k]
            }
            out[i] = acc
        }
        return out
    }

    fun convertTo16kMono(decoded: DecodedPcmAudio): ConvertedAudioResult {
        val mono = downmixToMono(decoded.samples, decoded.channels)
        val resampled = resampleMono(mono, decoded.sampleRate, TARGET_SAMPLE_RATE)
        val wasConverted = decoded.sampleRate != TARGET_SAMPLE_RATE || decoded.channels != TARGET_CHANNELS
        val durationSec = resampled.size.toDouble() / TARGET_SAMPLE_RATE.toDouble()

        return ConvertedAudioResult(
            samples16kMono = resampled,
            originalSampleRate = decoded.sampleRate,
            originalChannels = decoded.channels,
            originalBitsPerSample = decoded.bitsPerSample,
            originalFormat = decoded.sourceFormat,
            durationSeconds = durationSec,
            wasConverted = wasConverted,
        )
    }

    fun shortsToFloatArray(pcm16: ShortArray, length: Int = pcm16.size): FloatArray {
        val out = FloatArray(length)
        for (i in 0 until length) {
            out[i] = pcm16[i] / 32768.0f
        }
        return out
    }

    fun encodeWav16kMono(samples: FloatArray): ByteArray {
        val dataSize = samples.size * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // mono
        header.putInt(TARGET_SAMPLE_RATE)
        header.putInt(TARGET_SAMPLE_RATE * 2)
        header.putShort(2) // block align
        header.putShort(16) // bits per sample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        out.write(header.array())

        val sampleBuf = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val clamped = s.coerceIn(-1.0f, 1.0f)
            sampleBuf.putShort((clamped * 32767.0f).roundToInt().toShort())
        }
        out.write(sampleBuf.array())
        return out.toByteArray()
    }
}
