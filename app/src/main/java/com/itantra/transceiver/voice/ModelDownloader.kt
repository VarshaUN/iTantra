package com.itantra.transceiver.voice

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * One-time download of the IndicConformer INT8 speech models (~190 MB per language) from Hugging Face, the
 * same source used by modules/offline-stt-benchmark. After this the app never needs the network again.
 * Blocking: call from a background thread.
 */
object ModelDownloader {

    private const val BASE =
        "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/main"
    private const val MIN_MODEL_BYTES = 50_000_000L

    fun downloadStt(paths: VoiceModelPaths, lang: VoiceLanguage, onProgress: (Int) -> Unit) {
        require(lang.sttSupported) { "No speech model for ${lang.displayName}" }
        paths.sttDir(lang).mkdirs()
        download("$BASE/${lang.code}/model.int8.onnx", paths.sttModel(lang), MIN_MODEL_BYTES, onProgress)
        download("$BASE/tokens.txt", paths.sttTokens(lang), 1L) { }
    }

    private fun download(url: String, dest: File, minBytes: Long, onProgress: (Int) -> Unit) {
        if (dest.isFile && dest.length() >= minBytes) return

        val part = File(dest.parentFile, dest.name + ".part")
        part.delete()
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) {
                throw IOException("HTTP ${connection.responseCode} while downloading ${dest.name}")
            }
            val total = connection.contentLengthLong
            var done = 0L
            var lastPercent = -1
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        if (total > 0) {
                            val percent = (done * 100 / total).toInt()
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (part.length() < minBytes) {
                part.delete()
                throw IOException("Downloaded file for ${dest.name} is too small - check your connection")
            }
            dest.delete()
            if (!part.renameTo(dest)) throw IOException("Could not save ${dest.name}")
        } finally {
            connection.disconnect()
            if (part.exists()) part.delete()
        }
    }
}
