package com.itantra.offlinesttbenchmark.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.itantra.offlinesttbenchmark.model.DownloadableFile
import com.itantra.offlinesttbenchmark.model.ModelFilesSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ModelInstallStatus(
    val isInstalled: Boolean,
    val modelDir: File,
    val totalSizeBytes: Long,
    val missingFiles: List<String>,
)

data class DownloadProgress(
    val currentFile: String,
    val fileIndex: Int,
    val totalFiles: Int,
    val bytesDownloaded: Long,
    val totalBytes: Long,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

object ModelStorage {

    fun getModelsRootDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "models").apply { mkdirs() }
    }

    fun getSamplesDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "samples").apply { mkdirs() }
    }

    fun getModelDir(context: Context, spec: ModelFilesSpec): File {
        return File(getModelsRootDir(context), spec.folderName)
    }

    fun checkInstallStatus(context: Context, spec: ModelFilesSpec): ModelInstallStatus {
        val dir = getModelDir(context, spec)
        var totalSize = 0L
        val missing = mutableListOf<String>()

        for (fileSpec in spec.files) {
            val f = File(dir, fileSpec.relativePath)
            if (!f.exists() || !f.isFile || f.length() < 1024L) {
                missing += fileSpec.relativePath
            } else {
                totalSize += f.length()
            }
        }

        return ModelInstallStatus(
            isInstalled = missing.isEmpty(),
            modelDir = dir,
            totalSizeBytes = totalSize,
            missingFiles = missing,
        )
    }

    fun listSampleAudioFiles(context: Context): List<File> {
        val dir = getSamplesDir(context)
        val extensions = setOf("wav", "mp3", "m4a", "aac", "ogg", "opus", "flac", "3gp", "amr")
        return dir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in extensions }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    suspend fun downloadModel(
        context: Context,
        spec: ModelFilesSpec,
        onProgress: (DownloadProgress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val dir = getModelDir(context, spec).apply { mkdirs() }
        val totalFiles = spec.files.size

        spec.files.forEachIndexed { idx, fileSpec ->
            val target = File(dir, fileSpec.relativePath)
            if (target.exists() && target.length() >= fileSpec.expectedMinBytes) {
                onProgress(
                    DownloadProgress(
                        currentFile = fileSpec.relativePath,
                        fileIndex = idx + 1,
                        totalFiles = totalFiles,
                        bytesDownloaded = target.length(),
                        totalBytes = target.length(),
                    ),
                )
                return@forEachIndexed
            }

            downloadSingleFile(
                fileSpec = fileSpec,
                targetFile = target,
                fileIndex = idx + 1,
                totalFiles = totalFiles,
                onProgress = onProgress,
            )
        }
    }

    private fun downloadSingleFile(
        fileSpec: DownloadableFile,
        targetFile: File,
        fileIndex: Int,
        totalFiles: Int,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        targetFile.parentFile?.mkdirs()
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.part")
        if (tmpFile.exists()) tmpFile.delete()

        var connection: HttpURLConnection? = null
        try {
            var currentUrl = fileSpec.url
            var redirects = 0
            while (true) {
                connection?.disconnect()
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 30_000
                    readTimeout = 60_000
                    setRequestProperty("User-Agent", "iTantra-OfflineSttBenchmark/1.0")
                }
                connection = conn
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect without Location for ${fileSpec.url}")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    require(redirects <= 10) { "Too many redirects downloading ${fileSpec.url}" }
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code while downloading ${fileSpec.url}")
                }
                break
            }

            val conn = connection!!
            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            val buffer = ByteArray(64 * 1024)

            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    var lastReported = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= 256 * 1024 || downloaded == totalBytes) {
                            lastReported = downloaded
                            onProgress(
                                DownloadProgress(
                                    currentFile = fileSpec.relativePath,
                                    fileIndex = fileIndex,
                                    totalFiles = totalFiles,
                                    bytesDownloaded = downloaded,
                                    totalBytes = totalBytes,
                                ),
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                throw IllegalStateException("Failed to rename ${tmpFile.name} to ${targetFile.name}")
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        } finally {
            connection?.disconnect()
        }
    }
}
