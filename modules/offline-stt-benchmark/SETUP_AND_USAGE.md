# Setup, Installation, and Physical Device Benchmark Guide

## 1. Prerequisites

- **JDK 17** (`JAVA_HOME` configured)
- **Android SDK** (`compileSdk = 34`, `minSdk = 24`, `targetSdk = 34`, `build-tools;34.0.0`, `platform-tools`)
- **Physical Android device** (e.g., Samsung Galaxy S23) with **USB Debugging** enabled (`Settings -> Developer options -> USB debugging`)
- **Python 3.10+** (for helper download and WER evaluation scripts)

## 2. Project Layout

```text
modules/offline-stt-benchmark/
├── android-app/                   # Complete Kotlin Jetpack Compose Android app
│   ├── app/
│   │   ├── libs/
│   │   │   └── sherpa-onnx-2.0.4.aar
│   │   └── src/
│   │       ├── main/java/com/itantra/offlinesttbenchmark/
│   │       │   ├── MainActivity.kt
│   │       │   ├── audio/{PcmAudioProcessor.kt, AndroidAudioLoader.kt}
│   │       │   ├── data/ModelStorage.kt
│   │       │   ├── metrics/{WerCalculator.kt, MemoryProfiler.kt, BenchmarkMetrics.kt}
│   │       │   ├── model/ModelSpec.kt
│   │       │   ├── stt/SherpaSttEngine.kt
│   │       │   └── ui/BenchmarkViewModel.kt
│   │       └── test/java/com/itantra/offlinesttbenchmark/
│   │           ├── audio/PcmAudioProcessorTest.kt
│   │           └── metrics/{WerCalculatorTest.kt, BenchmarkMetricsTest.kt}
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── gradle/libs.versions.toml
├── models/                        # Downloaded ONNX INT8 models (not committed to git)
│   ├── indicconformer-int8-hi/
│   └── indicconformer-int8-kn/
├── scripts/
│   ├── download_models.py         # Downloads Hindi/Kannada models & pushes via ADB
│   └── evaluate_wer.py            # Offline WER/CER verification script
├── SETUP_AND_USAGE.md
├── benchmark_report.md            # Experiment report (deliverable #9)
├── README.md.txt                  # Original repo placeholder (preserved)
└── benchmark_report.md.txt        # Original repo placeholder (preserved)
```

## 3. Building and Running Unit Tests

`app/build.gradle.kts` automatically downloads and SHA-256-verifies `sherpa-onnx-2.0.4.aar` into `android-app/app/libs/` during `preBuild` if it is missing (since `*.aar` binaries are excluded from Git).

From `modules/offline-stt-benchmark/android-app/`:

```powershell
# Windows PowerShell
$env:JAVA_HOME = "C:\Users\Chinmayi\AppData\Local\Programs\jdk-17"
$env:ANDROID_HOME = "C:\Users\Chinmayi\AppData\Local\Android\Sdk"
.\gradlew.bat testDebugUnitTest assembleDebug
```

The debug APK is generated at:
`android-app/app/build/outputs/apk/debug/app-debug.apk`

## 4. Installing on a Physical Android Phone (Samsung S23)

1. Connect your Android phone via USB and verify ADB sees it:
   ```powershell
   adb devices -l
   ```
2. Install the debug APK:
   ```powershell
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## 5. Downloading & Deploying Models

### Option A: Download via script on PC and push via ADB (recommended)

```powershell
# Download primary AI4Bharat IndicConformer INT8 models for Hindi & Kannada (~188.4 MiB / 197.6 MB each)
python scripts/download_models.py --variant compact --adb-push

# Optional: also download the 600M multilingual CTC INT8 variant (~628 MiB / 658.6 MB each)
python scripts/download_models.py --variant 600m --adb-push

# Optional: download the offline fallback Whisper Small Multilingual INT8 model (~375 MB)
python scripts/download_models.py --variant compact --include-fallback --adb-push
```

Target device paths (app-specific external storage, requires no runtime storage permission):
- Hindi: `/sdcard/Android/data/com.itantra.offlinesttbenchmark/files/models/indicconformer-int8-hi/{model.int8.onnx, tokens.txt}`
- Kannada: `/sdcard/Android/data/com.itantra.offlinesttbenchmark/files/models/indicconformer-int8-kn/{model.int8.onnx, tokens.txt}`

### Option B: Download directly inside the Android app

1. Launch **iTantra Offline STT Benchmark** on the phone while connected to Wi-Fi.
2. Select **Hindi (hi)** -> **AI4Bharat IndicConformer INT8 (CTC)** -> tap **Download Model**.
3. Select **Kannada (kn)** -> **AI4Bharat IndicConformer INT8 (CTC)** -> tap **Download Model**.

## 6. Pushing Test Audio Clips (Optional)

You can select any recorded audio file (`.wav`, `.mp3`, `.m4a`, `.aac`, `.ogg`, `.opus`, `.flac`) via the Android file picker (**Pick Audio File**), or push clips via ADB so they appear as one-tap buttons under `samples/`:

```powershell
adb shell mkdir -p /sdcard/Android/data/com.itantra.offlinesttbenchmark/files/samples
adb push path\to\hindi_sample.wav /sdcard/Android/data/com.itantra.offlinesttbenchmark/files/samples/
adb push path\to\kannada_sample.wav /sdcard/Android/data/com.itantra.offlinesttbenchmark/files/samples/
```

The app automatically downmixes stereo/multi-channel audio to mono and resamples to **16,000 Hz float32 PCM** if the input file is not already 16 kHz mono.

## 7. Running Physical Device Benchmark & Offline Verification

1. **Enable Airplane Mode** on the phone (and verify Wi-Fi & mobile data are OFF).
2. Tap **Refresh** on the top banner in the app and confirm it shows:
   `OFFLINE MODE: No Active Network`.
3. Select **Hindi (hi)** -> tap **Load Model** -> record **Model Load Time (ms)**.
4. Select your recorded Hindi clip -> tap **Transcribe Offline**.
5. Enter the **Reference Transcript** in the text box to compute **WER (%)** in-app, and tap **Copy Markdown Report** to copy the exact measured metrics (`Audio Duration`, `Transcription Execution Time`, `RTF`, `Peak RAM RSS/VmHWM/PSS/Native`, `Model Size`, `Offline Verified`, `WER`).
6. Repeat steps 3–5 for **Kannada (kn)**.
7. *(Optional cross-check)* Collect ADB `meminfo` after decoding:
   ```powershell
   adb shell dumpsys meminfo com.itantra.offlinesttbenchmark
   ```
8. Paste all collected real-device outputs and measurements into `benchmark_report.md`.
