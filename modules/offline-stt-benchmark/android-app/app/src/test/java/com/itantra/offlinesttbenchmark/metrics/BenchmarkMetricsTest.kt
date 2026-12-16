package com.itantra.offlinesttbenchmark.metrics

import com.itantra.offlinesttbenchmark.model.ModelCatalog
import com.itantra.offlinesttbenchmark.model.ModelFamily
import com.itantra.offlinesttbenchmark.model.SttLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkMetricsTest {

    @Test
    fun `computeRtf calculates real time factor accurately`() {
        val rtf = BenchmarkResult.computeRtf(transcriptionTimeMs = 750L, audioDurationSec = 5.0)
        assertEquals(0.15, rtf, 1e-6)
    }

    @Test
    fun `computeRtf handles zero duration safely`() {
        assertEquals(0.0, BenchmarkResult.computeRtf(500L, 0.0), 1e-6)
    }

    @Test
    fun `model catalog configures Hindi and Kannada IndicConformer INT8 specs`() {
        val hi = ModelCatalog.getSpec(ModelFamily.INDIC_CONFORMER_INT8, SttLanguage.HINDI)
        val kn = ModelCatalog.getSpec(ModelFamily.INDIC_CONFORMER_INT8, SttLanguage.KANNADA)
        val fallback = ModelCatalog.getSpec(ModelFamily.FALLBACK_WHISPER_SWIFT_INT8, SttLanguage.KANNADA)

        assertFalse(hi.family.isFallback)
        assertTrue(hi.files.any { it.url.contains("/hi/model.int8.onnx") })
        assertTrue(kn.files.any { it.url.contains("/kn/model.int8.onnx") })
        assertTrue(fallback.family.isFallback)
        assertEquals("decoder.int8.onnx", fallback.decoderModelRelPath)
    }
}
