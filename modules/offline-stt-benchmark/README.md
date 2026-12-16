# Offline Speech-to-Text (STT) Benchmark

Offline on-device Speech-to-Text Android Kotlin application and benchmark suite using **sherpa-onnx** (`v2.0.4`) and **AI4Bharat IndicConformer INT8** for **Hindi (`hi`)** and **Kannada (`kn`)**, evaluated on a physical **Samsung Galaxy S23 FE (`SM-S711U1`)** in Airplane Mode.

## Quick Summary (Samsung Galaxy S23 FE, 4 CPU Threads, Offline)

| Language | Audio Clip | Model Size | Model Load | Inference | RTF | WER / Word Acc | CER / Char Acc | Kernel `VmHWM` |
|---|---|---|---|---|---|---|---|---|
| **Hindi (`hi`)** | `Hindi_test_final.wav` (Synthetic TTS, `11.904 s`) | `188.51 MiB` | `832 ms` | `600 ms` | `0.0504` | `8.33%` / `91.67%` | `2.97%` / `97.03%` | `578.0 MiB` |
| **Kannada (`kn`)** | `KANNADA.m4a` (Human-recorded, `12.523 s`) | `188.51 MiB` | `644 ms` | `632 ms` | `0.0505` | `13.33%` / `86.67%` | `5.22%` / `94.78%` | `601.6 MiB` |

- **No fallback required:** Both primary AI4Bharat IndicConformer INT8 models ran natively offline via `sherpa-onnx` (`OfflineNemoEncDecCtcModelConfig`).

## Contents

- [android-app/](android-app/) — Kotlin Jetpack Compose Android app (`OfflineSttBenchmark`) + 11 JVM unit tests (auto-downloads `sherpa-onnx-2.0.4.aar` with SHA-256 verification on build).
- [scripts/download_models.py](scripts/download_models.py) — Downloads Hindi and Kannada IndicConformer INT8 ONNX models and pushes them via ADB.
- [scripts/evaluate_wer.py](scripts/evaluate_wer.py) — Unicode NFC-normalized WER/CER calculator for Devanagari and Kannada.
- [audio_samples/Hindi_test_final.wav](audio_samples/Hindi_test_final.wav) — Synthetic `16 kHz` mono PCM WAV test clip used for the Hindi benchmark.
- [SETUP_AND_USAGE.md](SETUP_AND_USAGE.md) — Build, ADB installation, model deployment, and physical-device measurement guide.
- [benchmark_report.md](benchmark_report.md) — Complete experiment report, device specs, metrics, issues, and conclusions.
