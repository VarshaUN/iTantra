import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// ---- sherpa-onnx (offline STT + TTS) ---------------------------------------------------------------
// 1.13.8 is deliberately pinned: it still bundles espeak-ng, which Piper voices need for phonemization.
// sherpa-onnx >= 2.0.0 ignores the VITS data dir (the app then cannot speak Piper voices), see docs/RUNNING.md.
val sherpaOnnxVersion = "1.13.8"
val sherpaOnnxSha256 = "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"
val sherpaOnnxAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar")

abstract class DownloadSherpaOnnxTask : DefaultTask() {
    @get:Input
    abstract val downloadUrl: Property<String>

    @get:Input
    abstract val expectedSha256: Property<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun download() {
        val dest = outputFile.get().asFile
        val expected = expectedSha256.get()
        if (dest.exists() && sha256Of(dest) == expected) return

        dest.parentFile.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        tmp.delete()
        val url = downloadUrl.get()
        logger.lifecycle("Downloading $url")
        URI(url).toURL().openStream().use { input ->
            tmp.outputStream().use { output -> input.copyTo(output) }
        }
        val actual = sha256Of(tmp)
        if (actual != expected) {
            tmp.delete()
            throw GradleException("SHA-256 mismatch for sherpa-onnx AAR: expected $expected but got $actual")
        }
        dest.delete()
        tmp.renameTo(dest)
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

val downloadSherpaOnnx = tasks.register<DownloadSherpaOnnxTask>("downloadSherpaOnnx") {
    description = "Downloads sherpa-onnx-$sherpaOnnxVersion.aar (once) and verifies its SHA-256."
    downloadUrl.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar")
    expectedSha256.set(sherpaOnnxSha256)
    outputFile.set(sherpaOnnxAar)
    outputs.upToDateWhen {
        val f = outputFile.get().asFile
        f.exists() && f.length() > 0
    }
}

tasks.named("preBuild").configure { dependsOn(downloadSherpaOnnx) }

android {
    namespace = "com.itantra.transceiver"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.itantra.transceiver"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Real phones only (64-bit + 32-bit ARM for budget phones like Galaxy M11). Add "x86_64" for an emulator.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(files(sherpaOnnxAar) { builtBy(downloadSherpaOnnx) })
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}