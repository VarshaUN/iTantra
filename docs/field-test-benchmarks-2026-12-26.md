# iTantra Field Test Benchmarks — 2026-12-26

## Devices Tested
| Role (primary) | Model | Serial | OS / ABI | BLE Extended Adv / Coded PHY |
|---|---|---|---|---|
| Sender / BLE Server | Xiaomi/Redmi `23076RN4BI` | `bcd988d874dd` | Android 15 / `arm64-v8a` | **No** (falls back to legacy `LE 1M`, `TX_POWER_HIGH`) |
| Receiver / BLE Client | Samsung Galaxy S23 `SM-S911B` | `RZCXA0ZRKWJ` | Android 17 / `arm64-v8a` | **Yes** (`Extended LE Coded`, `txPower=1 dBm`) |

Build: `app-debug.apk` (41.96 MB), `sherpa-onnx-1.13.8.aar` (SHA-256 verified), unit tests **32/32 passing**.

---

## 1. Speech-to-Text (STT) — IndicConformer INT8 (Hindi)
Device: `23076RN4BI` (CPU, 4 threads, `AudioSource.VOICE_RECOGNITION`).

| # | Audio (s) | Mic Peak | STT (ms) | RTF | Payload (B) | Notes |
|---:|---:|---:|---:|---:|---:|---|
| 1 | 2.26 | 0.183 | 351 | 0.155 | 69 | + 1,539 ms cold model load |
| 2 | 2.58 | 0.107 | 379 | 0.147 | 71 | |
| 3 | 2.34 | 0.126 | 356 | 0.152 | 90 | |
| 4 | 1.78 | 0.140 | 296 | 0.166 | 48 | |
| 5 | 1.58 | 0.080 | 224 | 0.142 | 30 | |
| 6 | 2.38 | 0.093 | 354 | 0.149 | 59 | |
| 7 | 2.50 | 0.334 | 389 | 0.156 | 42 | |
| 8 | 1.88 | 0.140 | 318 | 0.169 | 39 | |

- **Average STT latency:** `333.4 ms` (`224–389 ms`)
- **Average audio length:** `2.16 s` (`1.58–2.58 s`)
- **Overall RTF:** `0.154` (**~6.5× faster than real-time**)
- **Average wire payload:** `56.0 B` (`30–90 B`, UTF-8 text only)
- **SOS wire payloads:** `44 B` (English), `95 B` (Hindi/Kannada), `110–112 B` (Marathi/Tamil)
- **Short accidental taps:** 2 events logged `0.00 s captured` and were safely rejected.

---

## 2. Text-to-Speech (TTS) — Piper VITS (`sherpa-onnx` 1.13.8, 2 threads)
Device: `SM-S911B` (cold preload times from both phones included).

### Cold Model Load
| Model | `SM-S911B` | `23076RN4BI` |
|---|---:|---:|
| `vits-piper-hi_IN-rohan-medium` | `739 ms` | `1,541 ms` *(earlier cold start: `2,251 ms`)* |
| `vits-piper-en_US-lessac-medium` | `691 ms` | `1,543 ms` |

### Synthesis Latency on `SM-S911B`
- **Hindi Piper (16 runs: 14 voice + 2 SOS, `23.0 s` total speech):**
  - First audio: avg **`181.9 ms`** (`108–377 ms`)
  - Total synthesis: `3,371 ms` → **overall RTF `0.147` (~6.8× faster than real-time)**
  - Multi-sentence SOS chunking:
    - `3.1 s` SOS: first audio **`184 ms`**, total `410 ms`
    - `3.3 s` SOS: first audio **`180 ms`**, total `414 ms`
- **English Piper (1 SOS run, `1.9 s` speech):**
  - First audio **`95 ms`** (+ `691 ms` cold load), total **`234 ms`** (**RTF `0.123`**)
- **Android system TTS fallback:** Verified working for **Kannada**, **Marathi**, and **Tamil** (both regular messages and SOS alerts).

---

## 3. Bluetooth Transport & Range Comparison
| Metric | Classic RFCOMM | BLE (GATT) |
|---|---|---|
| **Observed practical range** | **`35 m+`** | **`~2 m`** (field test with background watch-app traffic) |
| **MTU negotiated** | N/A (stream) | **`517 B`** |
| **Connection interval / timeout** | N/A | `30.00 ms` / `5,000 ms` supervision timeout |
| **Established RSSI (`SM-S911B`)** | N/A | `-22 dBm` close (`-21 dBm` via `readRemoteRssi`); earlier session `-72 dBm` |
| **PHY negotiation** | Classic BR/EDR | `SM-S911B` requested `PHY_LE_CODED (S=8)` → `onPhyUpdate tx=4 rx=4 status=6` (unsupported on `23076RN4BI`, stayed on `LE 1M`) |
| **BLE disconnect reason codes observed** | — | `Reason[8]` (`Connection Timeout`), `Reason[62]` (`Conn Failed to Establish`), `Reason[19]` (remote BT off), `Reason[22]` (local close) |
| **BLE session duration** | Stable across 35 m+ | `2 min 38 s` (`12:27:08` → `12:29:46`, ended with `Reason[8]`) |

*(Note: Phone 1 and Phone 2 wall clocks differed by ~0.8 s during this run, so raw send→receive timestamp deltas of ~0.83–1.22 s reflect that offset plus actual radio/processing time.)*

---

## 4. Issues Found & Fixed During Testing
1. **Models appeared missing after `adb push` (Android 15/17):** `adb push` created `models/stt` and `models/tts` owned by `shell:ext_data_rw` with mode `2770`, blocking app reads. Fixed on both devices with `chmod -R 775` and added automatically to `scripts/fetch_models.py`.
2. **Push-to-talk UX & gesture reliability:**
   - Replaced `detectTapGestures` with `awaitEachGesture` (consumes touch events so `verticalScroll` cannot cancel holds).
   - Added clear button state labels (`Type only` for non-STT languages, `Model missing`, active language).
   - Displayed the latest Activity line right beneath the button; added `iTantraVoice` logcat logging and mic duration/peak amplitude logging.
   - `AudioRecorder`: safer buffer size, `VOICE_RECOGNITION` → `MIC` fallback, `RECORDSTATE_RECORDING` check, and `stop()` called before `thread.join()` (moved off UI thread).
3. **BLE robustness & Long Range support (`BleManager.kt`):**
   - Fixed `handleServerClientDisconnected` so unrelated background devices (e.g. `com.noisefit` watch app polling every ~20 s) cannot clear `reassembler` or fail pending operations when `subscribedClientDevice == null`.
   - Added Bluetooth 5 `LE Coded PHY (S=8)` extended advertising (with automatic legacy fallback), scanning (`PHY_LE_ALL_SUPPORTED`), `connectGatt` PHY mask, `setPreferredPhy`, and `iTantraBLE` logging.
4. **Known remaining gap:** SOS packets (`V1|<lang>|SOS|<text>`) do not yet include sender identity or GPS coordinates; the receiver identifies the sender only implicitly from the 1-to-1 Bluetooth connection.

---

## Raw Log Files (Local)
- `logs/20261226_123157_23076RN4BI_bcd988d874dd_itantra.log`
- `logs/20261226_123157_23076RN4BI_bcd988d874dd_bt_events.log`
- `logs/20261226_123307_SM-S911B_RZCXA0ZRKWJ_itantra.log`
- `logs/20261226_123307_SM-S911B_RZCXA0ZRKWJ_bt_events.log`
