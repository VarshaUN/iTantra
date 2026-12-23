package com.itantra.transceiver.voice

/**
 * Languages supported by the voice bridge.
 *
 * STT: AI4Bharat IndicConformer INT8 (Hindi, Kannada) via sherpa-onnx.
 * TTS: Piper VITS voices via sherpa-onnx (Hindi, English, Kannada, Marathi, Tamil, Telugu) and
 *      Meta MMS-TTS VITS (Odia, character frontend), with Android's built-in offline TextToSpeech
 *      as a fallback when the model files are not on the device.
 */
enum class VoiceLanguage(
    val code: String,
    val displayName: String,
    val localeTag: String,
    val sosText: String,
    val usesEspeak: Boolean = true,
) {
    HINDI("hi", "Hindi", "hi-IN", "मुझे मदद चाहिए। यह आपातकालीन संदेश है।"),
    KANNADA("kn", "Kannada", "kn-IN", "ನನಗೆ ಸಹಾಯ ಬೇಕು. ಇದು ತುರ್ತು ಸಂದೇಶ."),
    MARATHI("mr", "Marathi", "mr-IN", "मला मदत हवी आहे. हा आपत्कालीन संदेश आहे."),
    TAMIL("ta", "Tamil", "ta-IN", "எனக்கு உதவி வேண்டும். இது அவசர செய்தி."),
    TELUGU("te", "Telugu", "te-IN", "నాకు సహాయం కావాలి. ఇది అత్యవసర సందేశం."),
    ODIA("or", "Odia", "or-IN", "ମୋତେ ସାହାଯ୍ୟ ଦରକାର। ଏହା ଏକ ଜରୁରୀକାଳୀନ ସନ୍ଦେଶ ଅଟେ।", usesEspeak = false),
    ENGLISH("en", "English", "en-US", "I need help. This is an emergency.");

    /** Speech-to-text is available for the IndicConformer languages (Hindi and Kannada). */
    val sttSupported: Boolean get() = this == HINDI || this == KANNADA

    val engineLabel: String get() = if (usesEspeak) "Piper" else "VITS-MMS"

    companion object {
        fun fromCode(code: String): VoiceLanguage? = entries.firstOrNull { it.code == code }
    }
}
