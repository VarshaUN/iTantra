import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
}

val sherpaOnnxAarVersion = "2.0.4"
val sherpaOnnxAarUrl =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxAarVersion/sherpa-onnx-$sherpaOnnxAarVersion.aar"
val sherpaOnnxAarSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
val sherpaOnnxAarFile = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxAarVersion.aar").asFile

val downloadSherpaOnnxAar by tasks.registering {
    description = "Downloads sherpa-onnx-$sherpaOnnxAarVersion.aar if missing and verifies SHA-256."
    outputs.file(sherpaOnnxAarFile)

    onlyIf {
        if (!sherpaOnnxAarFile.exists()) return@onlyIf true
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(sherpaOnnxAarFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        digest != sherpaOnnxAarSha256
    }

    doLast {
        sherpaOnnxAarFile.parentFile.mkdirs()
        val tmpFile = File(sherpaOnnxAarFile.parentFile, "${sherpaOnnxAarFile.name}.part")
        tmpFile.delete()
        logger.lifecycle("Downloading $sherpaOnnxAarUrl ...")

        var downloadedWithCurl = false
        try {
            val proc = ProcessBuilder(
                "curl", "-fL", "--retry", "3", "--connect-timeout", "20",
                "-o", tmpFile.absolutePath, sherpaOnnxAarUrl
            ).inheritIO().start()
            downloadedWithCurl = (proc.waitFor() == 0 && tmpFile.exists())
        } catch (_: Exception) {
            downloadedWithCurl = false
        }

        if (!downloadedWithCurl) {
            val client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(30))
                .build()
            val req = HttpRequest.newBuilder(URI.create(sherpaOnnxAarUrl)).GET().build()
            val resp = client.send(req, HttpResponse.BodyHandlers.ofFile(tmpFile.toPath()))
            if (resp.statusCode() !in 200..299) {
                tmpFile.delete()
                throw GradleException("HTTP ${resp.statusCode()} downloading $sherpaOnnxAarUrl")
            }
        }

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(tmpFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        if (digest != sherpaOnnxAarSha256) {
            tmpFile.delete()
            throw GradleException(
                "SHA-256 mismatch for ${sherpaOnnxAarFile.name}: expected $sherpaOnnxAarSha256, got $digest"
            )
        }
        Files.move(tmpFile.toPath(), sherpaOnnxAarFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        logger.lifecycle("Verified ${sherpaOnnxAarFile.name} (SHA-256: $digest)")
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(downloadSherpaOnnxAar)
}

android {
    namespace = "com.itantra.offlinesttbenchmark"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.itantra.offlinesttbenchmark"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a", "x86_64"))
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(files(sherpaOnnxAarFile) { builtBy(downloadSherpaOnnxAar) })

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
