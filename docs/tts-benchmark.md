# Offline Piper / VITS TTS Benchmark & Packaging Guide (`iTantra`)

Comprehensive evaluation of **Piper (VITS)** and **Meta MMS-TTS (VITS)** offline neural Text-to-Speech on Android, covering:
1. All **10 project languages** (support audit + **7 languages** benchmarked end-to-end on physical phone hardware).
2. **Manual packaging steps** for Kannada, Marathi, Tamil, and Telugu Piper models for `sherpa-onnx 1.13.8`.
3. **Odia (`facebook/mms-tts-ory`) quantization study** (`fp32` vs `QUInt8` vs `QInt8` vs `MatMul-QUInt8`).
4. **Kotlin app integration** (`TtsManager`, `TextNormalizer`, `AudioPlayer`, `VoiceController`) for startup preload, 2-thread inference, sentence-level streaming playback, and digit/number normalization.

---

## Executive Summary

- **9 of 10 target languages have official Piper voices:** Hindi, Gujarati, Marathi, Kannada, Malayalam, Tamil, Telugu, Bengali (`bn_BD`), and English.
- **All 6 benchmarked Piper languages run 2.6x–3.9x faster than real-time on a budget Snapdragon CPU (`--num-threads=2`):**
  - English (`0.257 RTF`), Marathi (`0.288 RTF`), Telugu (`0.314 RTF`), Hindi (`0.335 RTF`), Tamil (`0.341 RTF`), Kannada (`0.377 RTF` steady-state).
- **Odia has no Piper voice, so `facebook/mms-tts-ory` (VITS-MMS) was exported and tested:**
  - `fp32` (`109.02 MiB`) runs at **1.645 RTF** (~1.65x slower than real-time).
  - Dynamic `int8` quantization shrinks Odia storage by ~3x (`36.65 MiB`) and RAM (`~317 MiB → ~243 MiB`), **but slows synthesis down on ARM64** (`3.178 RTF` with `QUInt8`, `10.093 RTF` with `QInt8`) because VITS's HiFi-GAN decoder is 1D-convolution-heavy (`Conv` / `ConvTranspose`) and hits slow `ConvInteger` kernels in ONNX Runtime CPU.
- **2 CPU threads is the universal sweet spot** on big.LITTLE mobile SoCs (4–8 threads spill onto slower efficiency cores).
- **Hardware coverage note:** Benchmarked on a **7.2 GiB RAM** phone (Redmi 12 5G). A **4 GB RAM** device was not available during this benchmark run; because STT peaks near `600 MB` and each loaded TTS voice uses `~230–317 MiB` of RSS, 4 GB devices should keep `MAX_RESIDENT_VOICES` bounded (`<= 2`) and use the Voice tab's **Free memory** button when switching between heavy STT and TTS tasks.

---

## 1. 10-Language Support Audit

| Language | Official Piper (`rhasspy/piper-voices`) | Pre-packaged in `sherpa-onnx` `tts-models` | Benchmarked on Phone | Voice / Fallback Notes |
| :--- | :---: | :---: | :---: | :--- |
| **English** | Yes (40) | Yes (Piper) | Yes | `en_US-lessac-medium` |
| **Hindi** | Yes (3) | Yes (Piper) | Yes | `hi_IN-rohan-medium` (also `pratham`, `priyamvada`) |
| **Kannada** | Yes (1) | No | Yes | `kn_IN-google-medium` (45 speakers; packaged manually) |
| **Marathi** | Yes (1) | No | Yes | `mr_IN-google-medium` (9 speakers; packaged manually) |
| **Tamil** | Yes (1) | No | Yes | `ta_IN-google-medium` (40 speakers; packaged manually) |
| **Telugu** | Yes (3) | No | Yes | `te_IN-maya-medium` (1 speaker; packaged manually) |
| **Malayalam** | Yes (2) | Yes (Piper) | — | `ml_IN-arjun-medium`, `ml_IN-meera-medium` |
| **Gujarati** | Yes (1) | Yes (Mimic3 VITS) | — | Piper: `gu_IN-google-medium` |
| **Bengali** | Yes (1) | Yes (Coqui / Mimic3) | — | Piper: `bn_BD-google-medium` (Bangladesh Bengali) |
| **Odia** | **No (0)** | **No (0)** | Yes (`mms-tts-ory`) | No Piper voice; tested `facebook/mms-tts-ory` VITS-MMS fallback |

---

## 2. Test Device & Runtime Environment

| Component | Details |
| :--- | :--- |
| **Phone Model** | Redmi 12 5G (`23076RN4BI`) |
| **OS / ABI** | Android 15 (`arm64-v8a`) |
| **SoC / CPU** | Qualcomm `SM4450` (8 cores) |
| **System RAM** | 7.2 GiB |
| **TTS Engine** | `sherpa-onnx` `v1.13.8` (`sherpa-onnx-offline-tts`, CPU `onnxruntime`) |
| **Native Runtime Size** | `29.56 MiB` (`sherpa-onnx-offline-tts` `1.87 MiB`, `lib*.so` `26.33 MiB`, `libc++_shared.so` `1.36 MiB`) |

> **Why `sherpa-onnx 1.13.8` is pinned:** `sherpa-onnx >= 2.0.0` removed built-in `espeak-ng` and ignores `--vits-data-dir`. `v1.13.8` bundles `espeak-ng` directly and supports both Piper (`espeak-ng-data`) and VITS-MMS (`frontend = "characters"`).

---

## 3. On-Device Benchmark Results (`--num-threads=2`)

### A. Cross-Language Comparison (7 Languages)

| Language | Model | Precision / Type | `.onnx` Size | Standalone Dir Size | Synthesis Time | Audio Duration | **RTF** (lower = faster) | Cold Wall Time (incl. load) | Peak RAM (`VmRSS`) |
| :--- | :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| **English** | `en_US-lessac-medium` | Piper `fp32` (1 spk) | `60.22 MiB` | `77.39 MiB` | `1.476 s` | `5.735 s` | **0.257** (~3.9x RT) | `4.097 s` | `236,684 kB` (~231 MiB) |
| **Marathi** | `mr_IN-google-medium` | Piper `fp32` (9 spk) | `73.21 MiB` | `90.38 MiB` | `1.518 s` | `5.275 s` | **0.288** (~3.5x RT) | `5.901 s` | `250,084 kB` (~244 MiB) |
| **Telugu** | `te_IN-maya-medium` | Piper `fp32` (1 spk) | `60.29 MiB` | `77.46 MiB` | `1.822 s` | `5.803 s` | **0.314** (~3.2x RT) | `4.484 s` | `254,360 kB` (~248 MiB) |
| **Hindi** | `hi_IN-rohan-medium` | Piper `fp32` (1 spk) | `60.03 MiB` | `77.19 MiB` | `1.913 s` | `5.717 s` | **0.335** (~3.0x RT) | `4.118 s` | `276,860 kB` (~270 MiB) |
| **Tamil** | `ta_IN-google-medium` | Piper `fp32` (40 spk) | `73.27 MiB` | `90.44 MiB` | `2.141 s` | `6.274 s` | **0.341** (~2.9x RT) | `4.957 s` | `263,504 kB` (~257 MiB) |
| **Kannada** | `kn_IN-google-medium` | Piper `fp32` (45 spk) | `73.28 MiB` | `90.45 MiB` | `2.153 s` | `5.705 s` | **0.377** (~2.7x RT) | `5.921 s` | `258,620 kB` (~253 MiB) |
| **Odia** | `mms-tts-ory` | MMS-VITS `fp32` | `109.02 MiB` | `109.02 MiB` | `9.343 s` | `5.679 s` | **1.645** (0.61x RT) | `13.408 s` | `324,328 kB` (~317 MiB) |

*Note on Kannada initial cold cache:* The very first run immediately after pushing `kn_IN-google-medium.onnx` took `5.601 s` (`0.983` RTF, `12.755 s` wall); on steady-state re-verification right after, it ran at `2.153 s` (`0.377` RTF, `5.921 s` wall).
*Note on storage deduplication:* All Piper voices share the exact same `17.16 MiB` `espeak-ng-data` directory (`en_dict`, `hi_dict`, `kn_dict`, `mr_dict`, `ta_dict`, `te_dict` are all included). Bundling multiple Piper voices in an app only requires storing `espeak-ng-data` once.

### B. Thread Scaling (`1, 2, 4, 8` threads)

| Threads | English RTF (`en_US`) | Hindi RTF (`hi_IN`) | Odia `fp32` RTF (`ory`) |
| :---: | :---: | :---: | :---: |
| **1** | `0.427` (`5.837 s` wall) | `0.523` (`5.197 s` wall) | `3.866` (`27.389 s` wall) |
| **2 (Best)** | **`0.257`** (`4.097 s` wall) | **`0.335`** (`4.118 s` wall) | **`1.645`** (`13.408 s` wall) |
| **4** | `0.324` (`4.019 s` wall) | `0.528` (`5.266 s` wall) | `2.056` (`15.358 s` wall) |
| **8** | `0.596` (`5.701 s` wall) | `0.812` (`7.427 s` wall) | `2.453` (`18.288 s` wall) |

### C. Odia (`mms-tts-ory`) `int8` Quantization Comparison (`--num-threads=2`)

| Variant | Quantization Method | `.onnx` Size | Synthesis / Audio | **RTF** | Cold Wall Time | Peak RAM (`VmRSS`) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: |
| **`fp32` (Fastest)** | Unquantized export | `109.02 MiB` | `9.343 s` / `5.679 s` | **1.645** | `13.408 s` | `324,328 kB` (~317 MiB) |
| **`MatMul`-only `QUInt8`** | Quantize `MatMul`/`Gemm` only | `106.96 MiB` | `11.180 s` / `5.828 s` | `1.918` | — | — |
| **Full `QUInt8`** | `sherpa-onnx` `dynamic_quantization.py` | **`36.65 MiB`** | `18.655 s` / `5.870 s` | `3.178` | `26.612 s` | **`249,256 kB` (~243 MiB)** |
| **Full `QInt8`** | `onnxruntime` dynamic `QInt8` | `36.65 MiB` | `61.199 s` / `6.063 s` | `10.093` | `68.701 s` | — |

**Conclusion on Odia `int8`:** Dynamic `int8` cuts disk size by **66%** (`109 MiB → 36.7 MiB`) and RAM by **~23%** (`~317 MiB → ~243 MiB`) without hurting intelligibility, **but increases latency on ARM64 CPU** (`1.645 → 3.178 RTF` for `QUInt8`, `10.093 RTF` for `QInt8`) because VITS's HiFi-GAN decoder relies heavily on 1D `Conv` / `ConvTranspose` layers rather than `MatMul`. Recommendation for Odia: prefer **`fp32`** with short sentence chunking (or Android's built-in system voice when installed) over `int8`, unless disk space under 40 MB is strictly required.

---

## 4. Audio Quality Notes

All Piper models generate **22,050 Hz, 16-bit mono PCM WAV**; Odia `mms-tts-ory` generates **16,000 Hz, 16-bit mono PCM WAV**.

- **English (`en_US-lessac-medium`):** Very natural, clean articulation, accurate handling of times (`7:45 AM`), ordinals (`December 12th`), and numbers.
- **Marathi (`mr_IN-google-medium`):** Very natural female voice, smooth pronunciation and pacing.
- **Telugu (`te_IN-maya-medium`):** Very clear, smooth female voice with natural cadence.
- **Tamil (`ta_IN-google-medium`):** Clear, pleasant female voice; minor crispness on borrowed `/f/` sounds (`ஆஃப்லைன்`).
- **Kannada (`kn_IN-google-medium`):** Very natural female voice; handles Kannada script and transliterated English words cleanly.
- **Hindi (`hi_IN-rohan-medium`):** Clear and intelligible; slightly flatter cadence than English, with minor choppiness on Devanagari-transliterated English loanwords.
- **Odia (`mms-tts-ory` `fp32` & `QUInt8`):** Intelligible male voice, noticeably drier/more narrowband (`16 kHz`) than Piper. `QUInt8` sounds virtually identical to `fp32`.
- **Odia Digit Gotcha:** `facebook/mms-tts-ory` (`76` tokens) only has ASCII `0–9` in its vocabulary and **lacks Odia script digits (`୦–୯`)**. Unnormalized Odia digits (`୭`, `୪୫`, `୪`) were silently skipped during synthesis—which is why `TextNormalizer` in the Kotlin app now converts Odia digits (`୦–୯`) and numbers to Odia words before TTS.

---

## 5. Manual Packaging Steps (Kannada, Marathi, Tamil, Telugu)

Raw `.onnx` files in `rhasspy/piper-voices` have empty `metadata_props` and lack `tokens.txt` and `espeak-ng-data/`. `sherpa-onnx` requires:
1. `<stem>.onnx` with embedded ONNX `metadata_props`:
   - `model_type = "vits"`
   - `comment = "piper"`
   - `language = "<LanguageName>"` (e.g. `Kannada`, `Marathi`, `Tamil`, `Telugu`)
   - `voice = "<espeak_voice>"` (`kn`, `mr`, `ta`, `te` from `.onnx.json` `espeak.voice`)
   - `version = "1"`
   - `has_espeak = "1"`
   - `has_g2pw = "0"`
   - `n_speakers = "<num_speakers>"`
   - `sample_rate = "<sample_rate>"` (`22050`)
2. `tokens.txt` generated from `phoneme_id_map` in `<stem>.onnx.json` (skipping `"\n"` and multi-character keys, writing `<symbol> <id>` one per line in UTF-8).
3. `espeak-ng-data/` directory copied alongside the model (e.g. from any pre-packaged `sherpa-onnx` Piper archive such as `vits-piper-hi_IN-rohan-medium`).

### Download Links & Scripts (No Model Binaries Committed)

- **Official Piper voices:** `https://huggingface.co/rhasspy/piper-voices/tree/main`
  - Kannada: `kn/kn_IN/google/medium/kn_IN-google-medium.{onnx,onnx.json}`
  - Marathi: `mr/mr_IN/google/medium/mr_IN-google-medium.{onnx,onnx.json}`
  - Tamil: `ta/ta_IN/google/medium/ta_IN-google-medium.{onnx,onnx.json}`
  - Telugu: `te/te_IN/maya/medium/te_IN-maya-medium.{onnx,onnx.json}`
- **Odia VITS-MMS:** `https://huggingface.co/facebook/mms-tts-ory`
- **Reproducible scripts in this repo:**
  - `scripts/fetch_models.py` — fetches pre-packed STT + Piper EN/HI models and pushes via `adb`.
  - `scripts/package_piper_voice.py` — downloads and packages Kannada, Marathi, Tamil, or Telugu (`--preset kn|mr|ta|te`).
  - `scripts/export_odia_mms.py` — exports `facebook/mms-tts-ory` to ONNX (`--int8` optional).

```bash
# Example: fetch base models, then package Kannada and export Odia
python scripts/fetch_models.py --only tts --no-push
python scripts/package_piper_voice.py --preset kn \
  --espeak-data models_cache/models/tts/vits-piper-hi_IN-rohan-medium/espeak-ng-data
python scripts/export_odia_mms.py
```

---

## 6. Kotlin App Integration (`com.itantra.transceiver.voice`)

- **`VoiceController` (`init` + `selectLanguage`):** Preloads the active TTS voice once at app startup in a background coroutine so incoming messages avoid the ~4–6s cold model-load delay.
- **`TtsManager`:**
  - Runs `sherpa-onnx` `OfflineTts` with `TTS_THREADS = 2` and caches up to `2` loaded voices in RAM (`MAX_RESIDENT_VOICES = 2`).
  - Supports both Piper voices (`dataDir = espeak-ng-data`) and Odia VITS-MMS (`dataDir = ""` when `usesEspeak = false`).
  - Splits normalized text into sentences (`TextNormalizer.splitForTts`), synthesizes sentence-by-sentence, enqueues each audio chunk immediately to `AudioPlayer` (`AudioTrack` streaming thread) so playback starts on the first sentence, and logs exact `firstAudioMs` and `synthesisMs`.
- **`TextNormalizer`:**
  - Maps all Indic Unicode digits (`०-९`, `০-৯`, `૦-૯`, `୦-୯`, `௦-௯`, `౦-౯`, `೦-೯`, `൦-൯`) to ASCII `0–9`.
  - Expands numbers and `HH:MM` times to spoken words for English (`seven forty five`, `fifteen`) and Odia (`ସାତ ଟା ପଇଁଚାଳିଶ ମିନିଟ`, `ପନ୍ଦର`) so Odia VITS-MMS never drops digits.
- **Audio Stream / SOS Note:** Urgent SOS playback uses `AudioAttributes.USAGE_ALARM` (`STREAM_ALARM` for fallback `TextToSpeech`); this uses the alarm audio stream rather than guaranteeing a Do-Not-Disturb override across all Android OEMs.
