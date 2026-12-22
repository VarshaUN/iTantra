package com.itantra.offlinesttbenchmark.model

enum class SttLanguage(
    val code: String,
    val displayName: String,
    val sampleHint: String,
) {
    HINDI("hi", "Hindi", "Devanagari (hi)"),
    KANNADA("kn", "Kannada", "Kannada script (kn)"),
}

enum class ModelArchitecture {
    NEMO_CTC,
    WHISPER,
}

enum class ModelFamily(
    val id: String,
    val displayName: String,
    val sourceRepo: String,
    val architecture: ModelArchitecture,
    val isFallback: Boolean,
    val description: String,
) {
    INDIC_CONFORMER_INT8(
        id = "indicconformer_int8",
        displayName = "AI4Bharat IndicConformer INT8 (CTC)",
        sourceRepo = "parismitaglobalsolutions/indicconformer-sherpa-onnx",
        architecture = ModelArchitecture.NEMO_CTC,
        isFallback = false,
        description = "AI4Bharat IndicConformer Conformer-Large (120M) CTC MatMul INT8 (~198 MB/lang)",
    ),
    INDIC_CONFORMER_600M_INT8(
        id = "indicconformer_600m_int8",
        displayName = "AI4Bharat IndicConformer 600M INT8",
        sourceRepo = "Gowtham-Docglasses-AI/indic-conformer-600m-sherpa-onnx-int8",
        architecture = ModelArchitecture.NEMO_CTC,
        isFallback = false,
        description = "AI4Bharat IndicConformer 600M multilingual masked CTC INT8 (~659 MB/lang)",
    ),
    FALLBACK_WHISPER_SWIFT_INT8(
        id = "fallback_whisper_swift_int8",
        displayName = "Fallback: Whisper Small Multilingual INT8",
        sourceRepo = "parismitaglobalsolutions/indicconformer-sherpa-onnx",
        architecture = ModelArchitecture.WHISPER,
        isFallback = true,
        description = "Offline fallback Whisper-small INT8 encoder+decoder (~375 MB total)",
    ),
}

data class DownloadableFile(
    val relativePath: String,
    val url: String,
    val expectedMinBytes: Long,
)

data class ModelFilesSpec(
    val family: ModelFamily,
    val language: SttLanguage,
    val folderName: String,
    val files: List<DownloadableFile>,
    val primaryModelRelPath: String,
    val decoderModelRelPath: String? = null,
    val tokensRelPath: String,
)

object ModelCatalog {
    private const val PARISMITA_BASE =
        "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/main"
    private const val GOWTHAM_BASE =
        "https://huggingface.co/Gowtham-Docglasses-AI/indic-conformer-600m-sherpa-onnx-int8/resolve/main"

    fun getSpec(family: ModelFamily, language: SttLanguage): ModelFilesSpec {
        return when (family) {
            ModelFamily.INDIC_CONFORMER_INT8 -> {
                val lang = language.code
                ModelFilesSpec(
                    family = family,
                    language = language,
                    folderName = "indicconformer-int8-$lang",
                    files = listOf(
                        DownloadableFile(
                            relativePath = "model.int8.onnx",
                            url = "$PARISMITA_BASE/$lang/model.int8.onnx",
                            expectedMinBytes = 100_000_000L,
                        ),
                        DownloadableFile(
                            relativePath = "tokens.txt",
                            url = "$PARISMITA_BASE/tokens.txt",
                            expectedMinBytes = 10_000L,
                        ),
                    ),
                    primaryModelRelPath = "model.int8.onnx",
                    tokensRelPath = "tokens.txt",
                )
            }

            ModelFamily.INDIC_CONFORMER_600M_INT8 -> {
                val lang = language.code
                val modelName = "indicconformer-$lang.int8.onnx"
                ModelFilesSpec(
                    family = family,
                    language = language,
                    folderName = "indicconformer-600m-int8-$lang",
                    files = listOf(
                        DownloadableFile(
                            relativePath = modelName,
                            url = "$GOWTHAM_BASE/$modelName",
                            expectedMinBytes = 400_000_000L,
                        ),
                        DownloadableFile(
                            relativePath = "indicconformer-tokens.txt",
                            url = "$GOWTHAM_BASE/indicconformer-tokens.txt",
                            expectedMinBytes = 10_000L,
                        ),
                    ),
                    primaryModelRelPath = modelName,
                    tokensRelPath = "indicconformer-tokens.txt",
                )
            }

            ModelFamily.FALLBACK_WHISPER_SWIFT_INT8 -> {
                ModelFilesSpec(
                    family = family,
                    language = language,
                    folderName = "whisper-multilingual-swift-int8",
                    files = listOf(
                        DownloadableFile(
                            relativePath = "encoder.int8.onnx",
                            url = "$PARISMITA_BASE/whisper-multilingual-swift/encoder.int8.onnx",
                            expectedMinBytes = 50_000_000L,
                        ),
                        DownloadableFile(
                            relativePath = "decoder.int8.onnx",
                            url = "$PARISMITA_BASE/whisper-multilingual-swift/decoder.int8.onnx",
                            expectedMinBytes = 100_000_000L,
                        ),
                        DownloadableFile(
                            relativePath = "tokens.txt",
                            url = "$PARISMITA_BASE/whisper-multilingual-swift/tokens.txt",
                            expectedMinBytes = 100_000L,
                        ),
                    ),
                    primaryModelRelPath = "encoder.int8.onnx",
                    decoderModelRelPath = "decoder.int8.onnx",
                    tokensRelPath = "tokens.txt",
                )
            }
        }
    }
}
