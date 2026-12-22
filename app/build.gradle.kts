<<<<<<< HEAD
import java.net.URL
import java.security.MessageDigest

=======
>>>>>>> dd098fa4e62ddd28c6f31609bd3325734ad528246e39140c135b4a1d91fc6159
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

<<<<<<< HEAD
// ---- sherpa-onnx (offline STT + TTS) ---------------------------------------------------------------
// 1.13.8 is deliberately pinned: it still bundles espeak-ng, which Piper voices need for phonemization.
// sherpa-onnx >= 2.0.0 ignores the VITS data dir (the app then cannot speak Piper voices), see docs/RUNNING.md.
val sherpaOnnxVersion = "1.13.8"
val sherpaOnnxSha256 = "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"
val sherpaOnnxAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar").asFile

fun sha256Of(file: File): String {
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

val downloadSherpaOnnx by tasks.registering {
    description = "Downloads sherpa-onnx-$sherpaOnnxVersion.aar (once) and verifies its SHA-256."
    outputs.file(sherpaOnnxAar)
    onlyIf { !sherpaOnnxAar.exists() || sha256Of(sherpaOnnxAar) != sherpaOnnxSha256 }
    doLast {
        sherpaOnnxAar.parentFile.mkdirs()
        val tmp = File(sherpaOnnxAar.parentFile, sherpaOnnxAar.name + ".part")
        tmp.delete()
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar"
        logger.lifecycle("Downloading $url")
        URL(url).openStream().use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
        val actual = sha256Of(tmp)
        if (actual != sherpaOnnxSha256) {
            tmp.delete()
            throw GradleException("SHA-256 mismatch for sherpa-onnx AAR: expected $sherpaOnnxSha256 but got $actual")
        }
        sherpaOnnxAar.delete()
        tmp.renameTo(sherpaOnnxAar)
    }
}

tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(downloadSherpaOnnx) }

=======
>>>>>>> dd098fa4e62ddd28c6f31609bd3325734ad528246e39140c135b4a1d91fc6159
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
<<<<<<< HEAD

        // Real phones only (keeps the APK ~35 MB smaller). Add "x86_64" here to use an emulator.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
=======
>>>>>>> dd098fa4e62ddd28c6f31609bd3325734ad528246e39140c135b4a1d91fc6159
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
<<<<<<< HEAD
    implementation(files(sherpaOnnxAar) { builtBy(downloadSherpaOnnx) })
    implementation(libs.kotlinx.coroutines.android)
=======
>>>>>>> dd098fa4e62ddd28c6f31609bd3325734ad528246e39140c135b4a1d91fc6159
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}