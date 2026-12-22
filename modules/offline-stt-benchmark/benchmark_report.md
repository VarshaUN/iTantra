# Offline Speech-to-Text (STT) Experiment Report

**Project:** `iTantra` — `modules/offline-stt-benchmark`  
**Engine:** `sherpa-onnx` Android AAR (`v2.0.4`, `OfflineNemoEncDecCtcModelConfig`, `greedy_search`, `numThreads = 4`, CPU)  
**Primary Model:** AI4Bharat IndicConformer INT8 (`parismitaglobalsolutions/indicconformer-sherpa-onnx`, CTC-only, per-language masked, MatMul-only INT8)  
**Fallback Model:** Whisper Small Multilingual INT8 *(not triggered — no fallback required)*  
**Target Device:** Samsung Galaxy S23 FE (`samsung SM-S711U1`, board `r11q`, SoC `QTI SM8450`, Android 16 / API 36, `arm64-v8a`, `7,393,900 kB` total RAM)  
**Status:** **Completed on Physical Android Device**

> **Measurement Scope Note:** All performance, memory, and accuracy numbers below were collected directly on the physical Samsung Galaxy S23 FE in Airplane Mode (`OFFLINE MODE: No Active Network`). Accuracy metrics are based on **one test clip per language**: the Hindi clip (`Hindi_test_final.wav`) was **synthetically generated using TTS (`edge-tts`, `hi-IN-SwaraNeural`)**, whereas the Kannada clip (`KANNADA.m4a`) was **recorded by a human speaker**.

---

## 1. Implementation & Verification Summary

- **Android Kotlin Application:** [android-app](file:///C:/Users/Chinmayi/.gemini/antigravity/scratch/iTantra-main/modules/offline-stt-benchmark/android-app) (`com.itantra.offlinesttbenchmark`, Jetpack Compose Material 3, `minSdk = 24`, `targetSdk = 34`, `compileSdk = 34`).
- **sherpa-onnx Integration:** Bundled official `sherpa-onnx-2.0.4.aar` (`58,117,176` bytes / `55.42 MiB`) via `app/libs/` (`arm64-v8a`, `armeabi-v7a`, `x86_64`).
- **Audio Preprocessing Pipeline:**
  - `AndroidAudioLoader.kt`: Parses PCM/IEEE-float WAV directly and decodes `.m4a`/`.mp3`/`.aac`/`.ogg`/`.opus`/`.flac` via `MediaExtractor` + `MediaCodec`.
  - `PcmAudioProcessor.kt`: Downmixes multi-channel audio to mono and resamples to `16,000 Hz` float32 PCM (using a Hamming-windowed sinc low-pass filter when downsampling).
- **JVM Unit Tests (`.\gradlew.bat testDebugUnitTest`):** **11 / 11 passed** (0 failures, 0 errors, 0 skipped):
  - `PcmAudioProcessorTest`: 4/4 passed
  - `WerCalculatorTest`: 4/4 passed
  - `BenchmarkMetricsTest`: 3/3 passed
- **Debug APK Build (`.\gradlew.bat assembleDebug`):** **Succeeded** — `app-debug.apk` (`113,984,074` bytes / `108.70 MiB`).

---

## 2. Model Configuration & Verified On-Device Sizes

| Language | Model Folder on Phone | Files & Exact Sizes | Total Disk Size |
|---|---|---|---|
| **Hindi (`hi`)** | `/storage/emulated/0/Android/data/com.itantra.offlinesttbenchmark/files/models/indicconformer-int8-hi/` | `model.int8.onnx` (`197,595,593` B) + `tokens.txt` (`67,605` B) | `197,663,198` B (`188.51 MiB`) |
| **Kannada (`kn`)** | `/storage/emulated/0/Android/data/com.itantra.offlinesttbenchmark/files/models/indicconformer-int8-kn/` | `model.int8.onnx` (`197,595,728` B) + `tokens.txt` (`67,605` B) | `197,663,333` B (`188.51 MiB`) |

Both models were verified in `logcat` (`vocab_size=5633`, `model_type=EncDecCTCModelBPE`, `normalize_type=per_feature`, `subsampling_factor=4`). **No fallback model was required.**

---

## 3. Test Audio Details

| Language | Audio File | Audio Origin | Source Format & Channels | Conversion to 16 kHz Mono | Duration |
|---|---|---|---|---|---|
| **Hindi (`hi`)** | `Hindi_test_final.wav` (`380,972` B) | **Synthetic TTS** (`edge-tts`, `hi-IN-SwaraNeural`) | `WAV (PCM 16-bit)`, `16,000 Hz`, `1 ch` | Already `16 kHz` mono (`56 ms` load) | `11.904 s` (`190,464` samples) |
| **Kannada (`kn`)** | `KANNADA.m4a` | **Human-recorded** | `audio/mp4a-latm`, `48,000 Hz`, `1 ch` | Converted to `16 kHz` mono (`752 ms`) | `12.523 s` (`200,363` samples) |

---

## 4. Reference Transcripts, Actual Outputs, and Accuracy (WER / CER)

### Hindi (`hi`) — `Hindi_test_final.wav` (Synthetic TTS)
- **Reference Transcript (24 words):**
  > नमस्ते। मेरा नाम चिन्मयी है। आज हम बिना इंटरनेट के आवाज़ को लिखित शब्दों में बदलने वाले मोबाइल एप्लिकेशन का परीक्षण कर रहे हैं।
- **Actual Recognized Output:**
  > नमस्ते मेरा नाम चिन्मई है आज हम बिना इंटरनेट के आवाज़ को लिखित शब्दों में बदलने वाले मोबाइल एप्लिकेशन का परीक्षण कर रहे हैं
- **Errors (`S=2, I=0, D=0, N=24`):**
  1. `चिन्मयी → चिन्मई` (proper noun spelling variant: `य` + `ी` vs. `ई`)
  2. `एप्लिकेशन → एप्लीकेशन` (short-i matra `ि` [`U+093F`] vs. long-ee matra `ी` [`U+0940`]; visually subtle on screen, confirmed via codepoint diff)
- **WER / Word Accuracy:** **`8.33%`** WER / **`91.67%`** Word Accuracy
- **CER / Character Accuracy:** **`2.97%`** CER / **`97.03%`** Character Accuracy

### Kannada (`kn`) — `KANNADA.m4a` (Human-Recorded)
- **Reference Transcript (15 words):**
  > ನಮಸ್ಕಾರ. ನನ್ನ ಹೆಸರು ಚಿನ್ಮಯಿ. ಇಂದು ನಾವು ಇಂಟರ್ನೆಟ್ ಇಲ್ಲದೆ ಧ್ವನಿಯನ್ನು ಪಠ್ಯಕ್ಕೆ ಪರಿವರ್ತಿಸುವ ಮೊಬೈಲ್ ಅಪ್ಲಿಕೇಶನ್ ಅನ್ನು ಪರೀಕ್ಷಿಸುತ್ತಿದ್ದೇವೆ.
- **Actual Recognized Output:**
  > ನಮಸ್ಕಾರ ನನ್ನ ಹೆಸರು ಚಿನ್ಮ ಇಂದು ನಾವು ಇಂಟರ್ನೆಟ್ ಇಲ್ಲದೆ ಧ್ವನಿಯನ್ನು ಪರೀಕ್ಷೆ ಪರಿವರ್ತಿಸುವ ಮೊಬೈಲ್ ಅಪ್ಲಿಕೇಶನ್ ಅನ್ನು ಪರೀಕ್ಷಿಸುತ್ತಿದ್ದೇವೆ
- **Errors (`S=2, I=0, D=0, N=15`):**
  1. `ಚಿನ್ಮಯಿ → ಚಿನ್ಮ` (truncated proper noun)
  2. `ಪಠ್ಯಕ್ಕೆ → ಪರೀಕ್ಷೆ` (substitution)
- **WER / Word Accuracy:** **`13.33%`** WER / **`86.67%`** Word Accuracy
- **CER / Character Accuracy:** **`5.22%`** CER / **`94.78%`** Character Accuracy

---

## 5. Hindi vs. Kannada Comparison (Samsung Galaxy S23 FE, 4 Threads, Airplane Mode)

| Metric | Hindi (`hi`) — IndicConformer INT8 | Kannada (`kn`) — IndicConformer INT8 |
|---|---|---|
| **Audio Source Type** | Synthetic TTS (`Hindi_test_final.wav`) | Human-recorded (`KANNADA.m4a`) |
| **Audio Duration** | `11.904 s` | `12.523 s` |
| **Audio Preprocessing Time** | `56 ms` (already 16 kHz mono WAV) | `752 ms` (48 kHz AAC/M4A → 16 kHz mono) |
| **Model File Size** | `188.51 MiB` (`197,663,198` B) | `188.51 MiB` (`197,663,333` B) |
| **Model Loading Time** | `832 ms` | `644 ms` |
| **Transcription Execution Time** | `600 ms` | `632 ms` |
| **Real-Time Factor (RTF)** | `0.0504` (~19.8× faster than real time) | `0.0505` (~19.8× faster than real time) |
| **Word Error Rate (WER)** | `8.33%` (`S=2, I=0, D=0, N=24`) | `13.33%` (`S=2, I=0, D=0, N=15`) |
| **Word Accuracy (`100 - WER`)** | `91.67%` | `86.67%` |
| **Character Error Rate (CER)** | `2.97%` | `5.22%` |
| **Character Accuracy (`100 - CER`)** | `97.03%` | `94.78%` |
| **Sampled Peak RAM — Process RSS** | `574.0 MiB` *(in-app label: `574.0 MB`; during load: `469.4 MiB`)* | `597.8 MiB` *(in-app label: `597.8 MB`)* |
| **Sampled Peak RAM — PSS / Native Heap** | `531.9 MiB` / `358.1 MiB` | `547.8 MiB` / `359.3 MiB` |
| **Kernel `VmHWM` (Process Peak RSS)** | `578.0 MiB` *(in-app label: `578.0 MB`)* | `601.6 MiB` *(in-app label: `601.6 MB`)* |
| **Post-Run `adb shell dumpsys meminfo`** | Total PSS: `545,549 kB` (`532.8 MiB`) / Total RSS: `637,544 kB` (`622.6 MiB`) / Native Heap: `426,444 kB` (`416.4 MiB`) | Total PSS: `572,229 kB` (`558.8 MiB`) / Total RSS: `672,388 kB` (`656.6 MiB`) / Native Heap: `427,600 kB` (`417.6 MiB`) |
| **Offline Execution Verified** | `YES` (Airplane Mode, no active network) | `YES` (Airplane Mode, no active network) |
| **Fallback Model Required?** | No | No |

### Memory Measurement Units & Methodology Distinction
- **Binary MiB vs. `MB` Label:** In `MemoryProfiler.kt`, `/proc/self/status` (`VmRSS`, `VmHWM`) and `Debug.getPss()` return values in **KiB (`1024`-byte `kB`)**, and `Debug.getNativeHeapAllocatedSize()` returns **bytes**; all are divided by `1024.0` (or `1024.0 * 1024.0`), so the app's `"MB"` display represents **binary MiB** ($2^{20}$ bytes). `adb shell dumpsys meminfo` prints **KiB (`kB`)**.
- **In-app Sampled Peak RSS / PSS / Native Heap:** Polled every `25 ms` during model loading and decoding via `/proc/self/status` (`VmRSS`), `Debug.getPss()`, and `Debug.getNativeHeapAllocatedSize()`. Brief spikes shorter than `25 ms` may be missed by polling and captured by `VmHWM` instead.
- **Kernel `VmHWM`:** High-Water Mark resident set size tracked continuously by the Linux kernel across the process lifetime (`578.0 MiB` during Hindi; `601.6 MiB` during Kannada).
- **Post-Run `adb shell dumpsys meminfo`:** Android `ActivityManager` point-in-time snapshot captured via ADB *after* transcription finished (`TOTAL PSS` prorates shared pages; `TOTAL RSS` counts full shared pages). Post-run `TOTAL RSS` (`622.6 MiB` Hindi, `656.6 MiB` Kannada) is slightly higher than inference-time `VmHWM` (`578.0 MiB`, `601.6 MiB`) because Compose UI layout/text rendering for Section 4 and `dumpsys meminfo` inspection faulted additional pages into the process after `decode()` completed.

---

## 6. Issues Encountered and Solutions

1. **`sherpa-onnx` Android AAR Distribution:**
   - *Issue:* `sherpa-onnx` v2.0.4 Android AAR artifacts are not published on Maven Central or JitPack.
   - *Solution:* Bundled `sherpa-onnx-2.0.4.aar` directly from the official `k2-fsa/sherpa-onnx` v2.0.4 GitHub release into `app/libs/`.
2. **AI4Bharat IndicConformer Hybrid Architecture & Aggregate Tokenizer:**
   - *Issue:* Upstream AI4Bharat IndicConformer checkpoints use hybrid CTC+RNNT with an aggregate 22-language tokenizer that can mix scripts if exported unmasked.
   - *Solution:* Used per-language masked CTC-only MatMul INT8 ONNX exports (`parismitaglobalsolutions/indicconformer-sherpa-onnx`) with `OfflineNemoEncDecCtcModelConfig`.
3. **Samsung Galaxy S23 FE USB ADB Enumeration (`VID_04E8&PID_6860`):**
   - *Issue:* Initially only MTP/Modem USB interfaces appeared, and `adb` briefly returned `unauthorized` across daemon restarts.
   - *Solution:* Confirmed Samsung Auto Blocker was OFF, revoked USB debugging authorizations, re-toggled USB debugging in File Transfer mode, checked *Always allow from this computer*, and restarted the ADB server.
4. **Android 16 Scoped Storage Ownership (`Missing: model.int8.onnx, tokens.txt`):**
   - *Issue:* Directories created directly via `adb shell mkdir` under `/storage/emulated/0/Android/data/<pkg>/files/models/` were owned by `shell` instead of app UID `u0_a280`, so Android 16 FUSE blocked the app from reading them.
   - *Solution:* Created the directories and copied the files via `run-as com.itantra.offlinesttbenchmark` (`u0_a280:ext_data_rw` ownership), resolving detection without modifying app code.
5. **Excluded Invalid Run — Accidental Kannada Model on Earlier `Hindi.m4a` Clip:**
   - *Issue:* During an earlier run (`Hindi.m4a`, `6.763 s`), the app UI was scrolled down and still had `Kannada (kn)` selected (`197,663,333` B model), which phonetically transcribed the Hindi clip into Kannada script (`ಆಯ್ ಮೇರ ನಾಮ ಅರ್ಷಿತ್...`). Additionally, `Hindi.m4a` did not match the intended reference transcript.
   - *Solution:* Excluded that invalid run from final metrics, generated `Hindi_test_final.wav` (`16 kHz` mono PCM WAV) for the exact reference transcript via TTS, relaunched with `Hindi (hi)` (`197,663,198` B model) verified in `logcat`, and re-collected valid Hindi metrics.

---

## 7. Conclusions

1. **Both primary AI4Bharat IndicConformer INT8 models (`hi` and `kn`) run reliably offline** on a real Samsung Galaxy S23 FE (`SM-S711U1`, Android 16) using `sherpa-onnx` v2.0.4 with **no fallback model required**.
2. **Real-time speed is ~20× faster than real time on CPU (4 threads):** `RTF = 0.0504` for Hindi (`600 ms` for `11.904 s` audio) and `RTF = 0.0505` for Kannada (`632 ms` for `12.523 s` audio), with sub-second cold model loading (`832 ms` Hindi, `644 ms` Kannada).
3. **Memory footprint fits mid-to-high-end mobile devices cleanly:** ~`188.51 MiB` disk per language and ~`574–602 MB` peak RSS (`~532–559 MiB` PSS) on a `7.05 GiB` RAM phone.
4. **Accuracy on the single test clip per language:** `91.67%` word accuracy (`8.33%` WER, `2.97%` CER) on synthetic Hindi TTS audio and `86.67%` word accuracy (`13.33%` WER, `5.22%` CER) on human-recorded Kannada audio; remaining errors were primarily spelling/proper-noun variations (`चिन्मयी/चिन्मई`, `एप्लिकेशन/एप्लीकेशन`, `ಚಿನ್ಮಯಿ/ಚಿನ್ಮ`) plus one Kannada lexical substitution (`ಪಠ್ಯಕ್ಕೆ/ಪರೀಕ್ಷೆ`).
