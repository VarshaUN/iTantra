package com.itantra.transceiver.voice

/**
 * Languages supported by the voice bridge.
 *
 * STT: AI4Bharat IndicConformer INT8 (Hindi, Kannada) via sherpa-onnx.
 * TTS: Piper VITS voices via sherpa-onnx (Hindi, English; Kannada once a packaged voice is provided),
 *      with Android's built-in offline TextToSpeech as a fallback.
 */
enum class VoiceLanguage(
    val code: String,
    val displayName: String,
    val localeTag: String,
    val sosText: String,
) {
    HINDI("hi", "Hindi", "hi-IN", "मुझे मदद चाहिए। यह आपातकालीन संदेश है।"),
    KANNADA("kn", "Kannada", "kn-IN", "ನನಗೆ ಸಹಾಯ ಬೇಕು. ಇದು ತುರ್ತು ಸಂದೇಶ."),
    ENGLISH("en", "English", "en-US", "I need help. This is an emergency.");

    /** Speech-to-text is only available for the Indic languages (IndicConformer). */
    val sttSupported: Boolean get() = this != ENGLISH

    companion object {
        fun fromCode(code: String): VoiceLanguage? = entries.firstOrNull { it.code == code }
    }
}
