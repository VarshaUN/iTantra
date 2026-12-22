package com.itantra.transceiver.voice

import android.content.Context
import java.io.File

/**
 * Where models live on the phone. We use the app's external files dir so models can be pushed with adb
 * (see scripts/fetch_models.py) without root, and are removed automatically when the app is uninstalled:
 *
 *   /sdcard/Android/data/com.itantra.transceiver/files/models/
 *     stt/<hi|kn>/model.int8.onnx + tokens.txt          (AI4Bharat IndicConformer INT8)
 *     tts/vits-piper-hi_IN-rohan-medium/                (hi_IN-rohan-medium.onnx, tokens.txt, espeak-ng-data/)
 *     tts/vits-piper-en_US-lessac-medium/
 *     tts/vits-piper-kn_IN-google-medium/               (optional, needs packaging - see docs/RUNNING.md)
 */
class VoiceModelPaths(context: Context) {

    val root: File = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models"))

    fun sttDir(lang: VoiceLanguage): File = File(root, "stt/${lang.code}")
    fun sttModel(lang: VoiceLanguage): File = File(sttDir(lang), "model.int8.onnx")
    fun sttTokens(lang: VoiceLanguage): File = File(sttDir(lang), "tokens.txt")

    fun sttReady(lang: VoiceLanguage): Boolean =
        lang.sttSupported &&
            sttModel(lang).let { it.isFile && it.length() > MIN_STT_MODEL_BYTES } &&
            sttTokens(lang).let { it.isFile && it.length() > 0 }

    fun piperDir(lang: VoiceLanguage): File = File(
        root,
        when (lang) {
            VoiceLanguage.HINDI -> "tts/vits-piper-hi_IN-rohan-medium"
            VoiceLanguage.ENGLISH -> "tts/vits-piper-en_US-lessac-medium"
            VoiceLanguage.KANNADA -> "tts/vits-piper-kn_IN-google-medium"
        }
    )

    fun piperOnnx(lang: VoiceLanguage): File? =
        piperDir(lang).listFiles { f -> f.isFile && f.extension == "onnx" }?.firstOrNull()

    fun piperTokens(lang: VoiceLanguage): File = File(piperDir(lang), "tokens.txt")
    fun piperDataDir(lang: VoiceLanguage): File = File(piperDir(lang), "espeak-ng-data")

    fun piperReady(lang: VoiceLanguage): Boolean =
        piperOnnx(lang) != null && piperTokens(lang).isFile && piperDataDir(lang).isDirectory

    companion object {
        private const val MIN_STT_MODEL_BYTES = 50_000_000L
    }
}
