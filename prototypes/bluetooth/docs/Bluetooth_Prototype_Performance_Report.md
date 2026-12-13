# iTantra SIH'26 Bluetooth Prototype Final Report

## 1. Project Overview

**Project Name:** iTantra (`com.itantra.transceiver`)  
**Objective:** Implement, document, and empirically compare **Bluetooth Classic RFCOMM** and **Bluetooth Low Energy (BLE) GATT** for offline peer-to-peer messaging between Android smartphones, including chunked large-message transmission (`500 B`, `1 KB`, `2 KB`), CRC32 integrity verification, delivery reliability, round-trip time (RTT), short-range behaviour, and observational battery telemetry.

The iTantra application serves as an offline semantic transceiver. Before adding higher-level compression or audio layers, this prototype validates the underlying Bluetooth transport layer using a unified `BluetoothTransport` interface supporting both:
1. **Bluetooth Classic RFCOMM (`BluetoothManager.kt`):** Stream-based BR/EDR link (`SERVICE_UUID = 8ce255c0-200a-11e0-ac64-0800200c9a66`) using `StreamLineDecoder` for reliable `\n`-delimited framing across partial reads.
2. **BLE GATT (`BleManager.kt`):** Attribute-based LE link using dedicated GATT UUIDs (`BLE_SERVICE_UUID = b7e60001-4a7d-4e20-9a11-8ce255c00001`, RX Write `...0002`, TX Notify `...0003` + CCCD `0x2902`), MTU negotiation (`requestMtu(512)`), ATT-safe chunking (`BleFramer` / `BleReassembler`), and serialized write/notify callback sequencing (`CountDownLatch`).

---

## 2. Hardware, Software Setup & Connection Instructions

### Test Devices
- **Sender Device (Central / Client):** Samsung Galaxy S23 (`Preksha's S23`, `samsung SM-S911B`, running `Android 17 (API 37)` as recorded in Phase 4 CSV exports)
- **Receiver Device (Server / Peripheral):** Samsung Galaxy A50 (`Paramesh's A50`, running **Android 11 / API 30**, `android.hardware.bluetooth_le = true`)

### Software Stack & Permissions
- **IDE / Build:** Android Studio (`2026.1.4`), Kotlin `2.2.10`, Jetpack Compose (Material 3, BOM `2026.02.01`), AGP `9.4.0`, Gradle `9.6.0` (`minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`).
- **Permissions (`AndroidManifest.xml`):**
  - Android 11 and below (`API <= 30`, Galaxy A50): `BLUETOOTH`, `BLUETOOTH_ADMIN`, and `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`), plus device **Location** enabled for BLE scanning.
  - Android 12+ (`API >= 31`, Galaxy S23): `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (`usesPermissionFlags="neverForLocation"`), and `BLUETOOTH_ADVERTISE`.

### Build, Install & Connection Instructions
1. **Build & Install:** Run `gradlew.bat :app:assembleDebug` (or `prototypes\bluetooth\scripts\build.bat`) and install `app\build\outputs\apk\debug\app-debug.apk` on both phones via Android Studio or `adb install -r`.
2. **Classic RFCOMM Connection:**
   - Enable Bluetooth on both phones and pair them in Android **Settings → Bluetooth**.
   - Select **Classic RFCOMM** on both phones in the **Transceiver** tab.
   - Tap **START RECEIVER** on the Galaxy A50; tap **REFRESH PAIRED DEVICES**, select `Paramesh's A50`, and tap **CONNECT** on the Galaxy S23.
3. **BLE GATT Connection:**
   - Enable Bluetooth on both phones (and ensure **Location** is ON for Android ≤ 11).
   - Select **BLE** on both phones in the **Transceiver** tab.
   - Tap **START BLE SERVER** on the Galaxy A50; tap **SCAN BLE DEVICES**, select the discovered peer, and tap **CONNECT** on the Galaxy S23.

---

## 3. Architecture & Implementation Details

All implementation files live in package `com.itantra.transceiver` and are packaged verbatim in `prototypes/bluetooth/src/`:

- **`BluetoothTransport.kt`:** Shared interface (`TransportMode.RFCOMM`, `TransportMode.BLE`, `TransportConnectionState`, `Listener`, `AckListener`, `ChunkAckListener`, `getNegotiatedMtu()`, `getLastRssiDbm()`) and `ProtocolReceiverHandler` (shared receiver-side frame dispatcher for `C|`, `K|`, `T|`, and `A|` frames).
- **`BluetoothManager.kt`:** RFCOMM `BluetoothServerSocket` / `BluetoothSocket` management on `ioExecutor`, serialized writes on `writeExecutor` with `streamWriteLock`, `StreamLineDecoder` for partial stream reads, and `sessionGeneration` tracking to isolate stale threads.
- **`BleManager.kt`:** BLE Peripheral (`BluetoothGattServer` + `BluetoothLeAdvertiser` with service UUID in primary packet and name in scan response) and Central (`BluetoothLeScanner` + `connectGatt(..., TRANSPORT_LE)`), `requestMtu(512)`, `readRemoteRssi()`, API 33+ (`TIRAMISU`) vs legacy GATT overloads, `BleFramer`/`BleReassembler` (supporting 20-byte fallback at MTU 23), and `CountDownLatch`-serialized GATT writes/notifications.
- **`TestProtocol.kt`:**
  - Baseline 100-byte single-frame protocol (`\u0002ITANTRA:T|` and `A|`).
  - Large-message deterministic payload generator (`100 B`, `500 B`, `1024 B`, `2048 B`), CRC32 checksum (`java.util.zip.CRC32`), chunked frame encoder/parser (`\u0002ITANTRA:C|<session>|<seq>|<msgId>|<idx>|<total>|<totalBytes>|<crc32>|<len>|<data>`), and chunked ACK (`\u0002ITANTRA:K|...|<OK|CRC_FAIL>|...`).
  - `ChunkReassemblerEngine` supporting simultaneous in-flight `messageId`s, duplicate/out-of-order/missing chunk detection, incomplete-message expiration, reconstructed length + CRC32 verification, and receiver-side reassembly duration.
  - `StreamLineDecoder`, `TestStatisticsCalculator`, and extended `TestLabCsvExporter`.
- **`BatteryMonitor.kt`:** Samples `BatteryManager` (`BATTERY_PROPERTY_CAPACITY`, `BATTERY_PROPERTY_CHARGE_COUNTER`, `BATTERY_PROPERTY_CURRENT_NOW`) and `ACTION_BATTERY_CHANGED` (`EXTRA_VOLTAGE`, `EXTRA_TEMPERATURE`), returning `null` for unsupported hardware properties without fabricating values.
- **`TestLabController.kt` & `TestLabScreen.kt`:** Executes chunked/baseline test sessions off the main thread, measures RTT and chunk TX timing with `SystemClock.elapsedRealtimeNanos()`, executes timeout-driven retries (`maxRetries`), records cumulative connection/disconnection counters, samples battery before/after each run, and exports CSV via Android's Storage Access Framework (`CreateDocument("text/csv")`).
- **`MainActivity.kt`:** Hosts **Transceiver** and **Bluetooth Test Lab** tabs, transport selector, runtime permissions, and CSV file saving.

---

## 4. Test Methodology

- **Test Configuration:**
  - **Payload sizes tested:** `100 B` (Phase 3 single-frame baseline) and `500 B`, `1024 B` (`1 KB`), `2048 B` (`2 KB`) (Phase 4 chunked protocol with CRC32).
  - **Application chunk payload size:** `128 B` for all 500 B, 1 KB, and 2 KB runs (giving 4 chunks for 500 B, 8 chunks for 1 KB, and 16 chunks for 2 KB).
  - **BLE negotiated MTU:** `517 B` across all recorded Phase 4 BLE runs.
  - **Messages per run:** `100` | **Inter-message delay:** `50 ms` | **ACK timeout:** `3000 ms` | **Max retries:** `1` (Phase 4).
  - **Distances tested:** `1 m`, `3 m`, `5 m` (manually measured). `7 m` and `10 m` were **not tested**.
- **Timing Rules:** All RTT and duration values use `SystemClock.elapsedRealtimeNanos()` on a single device; receiver reassembly duration uses the receiver's monotonic clock (`end - start`). Unsynchronized wall clocks were never subtracted. `RTT / 2` is shown strictly as an **estimated** one-way latency.
- **Connection Attempts vs Message Delivery:**
  - The 6 baseline `100 B` runs did not log connection-attempt counters.
  - Phase 4 CSVs logged cumulative app-session `connection_attempts` (`5` up to `26`) and `successful_connections` (`1` up to `15`) across the overall testing session, with `0` mid-test disconnections in every recorded run. **Connection attempts reflect cumulative link-establishment actions across the testing session and are strictly distinct from per-run message delivery** (`100/100` reconstructed and CRC32-verified messages per run).

---

## 5. Recorded Performance Results (`100 B`, `500 B`, `1 KB`, `2 KB` at `1 m`, `3 m`, `5 m`)

### A. Baseline 100-Byte Results (Single-Frame Protocol, 6 Runs)

| Transport | Distance | Session ID | Messages Sent / ACKed | Delivery | Avg RTT | Median RTT | Min RTT | Max RTT | Est. One-Way (`RTT/2`, estimate) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| Classic RFCOMM | 1 m | `336fc2f5` | 100 / 100 | 100% | 38.73 ms | 31.09 ms | 15.78 ms | 113.02 ms | 19.36 ms |
| Classic RFCOMM | 3 m | `68e40798` | 100 / 100 | 100% | 45.42 ms | 36.19 ms | 13.85 ms | 126.53 ms | 22.71 ms |
| Classic RFCOMM | 5 m | `9f28186a` | 100 / 100 | 100% | 30.07 ms | 20.73 ms | 11.04 ms | 247.72 ms | 15.04 ms |
| BLE GATT | 1 m | `986de850` | 100 / 100 | 100% | 63.92 ms | 65.63 ms | 42.34 ms | 92.92 ms | 31.96 ms |
| BLE GATT | 3 m | `27565864` | 100 / 100 | 100% | 65.00 ms | 60.72 ms | 38.60 ms | 100.50 ms | 32.50 ms |
| BLE GATT | 5 m | `f199c916` | 100 / 100 | 100% | 65.49 ms | 61.05 ms | 46.07 ms | 111.43 ms | 32.75 ms |

### B. Chunked 500-Byte, 1-KB (1024 B), and 2-KB (2048 B) Results (`chunk_payload_size = 128 B`, Primary 18 Runs)

| Transport | Payload | Distance | Session ID | MTU / RSSI | Reconstructed / Sent | Retries | Avg RTT | Median RTT | Min RTT | Max RTT | Total Duration | Avg TX / Reassembly |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| RFCOMM | 500 B | 1 m | `6bf920af` | N/A / N/A | 100 / 100 (100%) | 0 | 44.49 ms | 39.49 ms | 19.81 ms | 136.53 ms | 1,749 ms | 0.32 ms / 5.99 ms |
| BLE | 500 B | 1 m | `5bb09f6e` | 517 / -76 dBm | 100 / 100 (100%) | 0 | 244.83 ms | 240.66 ms | 232.75 ms | 299.75 ms | 25,677 ms | 243.59 ms / 182.30 ms |
| RFCOMM | 500 B | 3 m | `1c400050` | N/A / N/A | 100 / 100 (100%) | 0 | 46.91 ms | 42.33 ms | 16.44 ms | 154.71 ms | 1,817 ms | 0.31 ms / 6.92 ms |
| BLE | 500 B | 3 m | `b103cdb1` | 517 / -85 dBm | 100 / 100 (100%) | 0 | 254.56 ms | 244.89 ms | 233.02 ms | 427.02 ms | 27,657 ms | 251.98 ms / 188.99 ms |
| RFCOMM | 500 B | 5 m | `52a3c2cf` | N/A / N/A | 100 / 100 (100%) | 0 | 54.46 ms | 42.93 ms | 20.00 ms | 238.72 ms | 1,360 ms | 0.30 ms / 6.60 ms |
| BLE | 500 B | 5 m | `71f7dc32` | 517 / -88 dBm | 100 / 100 (100%) | 0 | 258.67 ms | 247.57 ms | 231.98 ms | 453.86 ms | 27,252 ms | 255.34 ms / 192.56 ms |
| RFCOMM | 1024 B | 1 m | `14977234` | N/A / N/A | 100 / 100 (100%) | 0 | 63.81 ms | 53.62 ms | 29.73 ms | 196.35 ms | 1,997 ms | 0.41 ms / 11.42 ms |
| BLE | 1024 B | 1 m | `fba3c59b` | 517 / -72 dBm | 100 / 100 (100%) | 0 | 484.16 ms | 478.83 ms | 459.05 ms | 544.21 ms | 49,362 ms | 479.69 ms / 424.45 ms |
| RFCOMM | 1024 B | 3 m | `955f94ce` | N/A / N/A | 100 / 100 (100%) | 0 | 79.02 ms | 72.27 ms | 41.68 ms | 240.99 ms | 1,873 ms | 0.46 ms / 10.88 ms |
| BLE | 1024 B | 3 m | `c8c21f96` | 517 / -85 dBm | 100 / 100 (100%) | 0 | 505.23 ms | 496.39 ms | 461.11 ms | 780.53 ms | 51,439 ms | 499.85 ms / 440.81 ms |
| RFCOMM | 1024 B | 5 m | `d45729be` | N/A / N/A | 100 / 100 (100%) | 0 | 99.45 ms | 83.38 ms | 33.88 ms | 229.82 ms | 2,127 ms | 0.42 ms / 14.54 ms |
| BLE | 1024 B | 5 m | `9c299ec9` | 517 / -88 dBm | 100 / 100 (100%) | 0 | 508.23 ms | 502.42 ms | 465.73 ms | 705.44 ms | 51,951 ms | 503.64 ms / 444.09 ms |
| RFCOMM | 2048 B | 1 m | `52006603` | N/A / N/A | 100 / 100 (100%) | 0 | 344.01 ms | 318.14 ms | 176.18 ms | 553.45 ms | 2,952 ms | 0.66 ms / 19.49 ms |
| BLE | 2048 B | 1 m | `6a133ade` | 517 / -71 dBm | 100 / 100 (100%) | 0 | 969.08 ms | 961.58 ms | 949.11 ms | 1021.62 ms | 98,150 ms | 963.99 ms / 908.37 ms |
| RFCOMM | 2048 B | 3 m | `94e9cbd4` | N/A / N/A | 100 / 100 (100%) | 0 | 164.73 ms | 133.58 ms | 77.91 ms | 305.03 ms | 2,803 ms | 0.63 ms / 19.99 ms |
| BLE | 2048 B | 3 m | `79109c68` | 517 / -85 dBm | 100 / 100 (100%) | 0 | 984.05 ms | 978.88 ms | 939.56 ms | 1133.34 ms | 99,840 ms | 978.71 ms / 922.38 ms |
| RFCOMM | 2048 B | 5 m | `0fdd3478` | N/A / N/A | 100 / 100 (100%) | 0 | 251.03 ms | 237.71 ms | 186.71 ms | 458.14 ms | 3,052 ms | 0.76 ms / 22.11 ms |
| BLE | 2048 B | 5 m | `7ff91dc3` | 517 / -88 dBm | 100 / 100 (100%) | 0 | 1135.93 ms | 1085.72 ms | 956.45 ms | 1926.74 ms | 114,371 ms | 1124.28 ms / 1060.71 ms |

### C. Additional / Repeat Runs Recorded in `results/` (4 Runs)

| Transport | Payload | Distance | Session ID | CSV File | Reconstructed | Retries | Avg RTT | Median RTT | Min / Max RTT | Total Duration | Notes |
| :--- | :---: | :---: | :---: | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :--- |
| RFCOMM | 500 B | 1 m | `39df2be6` | `rfcomm_500b_1m_repeat_39df2be6.csv` | 100 / 100 | 0 | 42.63 ms | 35.57 ms | 17.05 / 108.42 ms | 2,123 ms | Exported at `distance_m=1.0` before 3 m update |
| RFCOMM | 2048 B | 1 m | `4544efa0` | `rfcomm_2048b_1m_retries_4544efa0.csv` | 100 / 100 | **23** | 1635.96 ms | 1759.21 ms | 84.25 / 3940.60 ms | 13,073 ms | Experienced 23 retransmissions; all 100 recovered |
| RFCOMM | 2048 B | 5 m | `eedcd91f` | `rfcomm_2048b_5m_repeat_eedcd91f.csv` | 100 / 100 | 0 | 1790.45 ms | 1811.79 ms | 834.47 / 2291.16 ms | 8,427 ms | Higher-latency repeat RFCOMM 2 KB run at 5 m |
| BLE | 2048 B | 5 m | `ac1cf650` | `ble_2048b_5m_repeat_ac1cf650.csv` | 100 / 100 | **3** | 1260.89 ms | 1144.68 ms | 1.37 / 3232.08 ms | 139,821 ms | RSSI `-96 dBm`; 3 retransmissions recovered 100/100 |

*(Note: All 28 recorded CSVs reported `missing_chunks = 0`, `duplicate_chunks = 0`, `out_of_order_chunks = 0`, `timeout_count = 0`, `checksum_failures = 0`, and `disconnections_during_test = 0`.)*

---

## 6. Delivery Time, Range & Chunk Reliability Analysis

- **Chunk & Message Delivery:** Across all 28 recorded CSV runs (**2,800 messages** total), every run finished with **100/100** CRC32-verified messages. Retransmission recovery was observed in two stressed 2 KB runs: `4544efa0` (RFCOMM, 23 retransmissions) and `ac1cf650` (BLE at `-96 dBm`, 3 retransmissions).
- **RTT & Throughput Scaling:**
  - **RFCOMM** completed primary 500 B–2 KB runs in **1.36–3.05 s** (`avg_tx_time_per_message_ms = 0.30–0.76 ms`), keeping mean RTT under **100 ms** up to 1 KB and **164.73–344.01 ms** at 2 KB (except repeat/retried 2 KB runs `4544efa0` / `eedcd91f` at `1635.96–1790.45 ms`).
  - **BLE** serialized every chunk (`4`, `8`, `16` chunks per message) on `onCharacteristicWrite` / `onNotificationSent` callbacks, yielding predictable linear scaling with payload size: ~**245–259 ms** at 500 B (`~26–28 s`), ~**484–508 ms** at 1 KB (`~49–52 s`), and ~**969–1136 ms** at 2 KB (`~98–114 s`).
- **Range & RSSI:** Both transports operated cleanly at **1 m, 3 m, and 5 m**, establishing a demonstrated range of **at least 5 metres**. BLE RSSI attenuated cleanly with distance (`-71` to `-76 dBm` at 1 m → `-85 dBm` at 3 m → `-88` to `-96 dBm` at 5 m). **7 m and 10 m were not tested**, so maximum range was not determined.

---

## 7. Observational Battery Readings & Limitations

Battery readings were sampled on the **Samsung Galaxy S23 (sender)** via `BatteryMonitor.kt` for all 22 Phase 4 runs (`500 B`, `1 KB`, `2 KB`). *(100 B baseline runs predated battery logging, and Galaxy A50 receiver battery was not logged in sender CSVs.)*

| Transport & Workload | Battery Level Before → After | Charge Counter Before → After (µAh) | Observed Charge Delta (µAh) | Current Before → After (µA) | Run Duration |
| :--- | :---: | :---: | :---: | :---: | :---: |
| RFCOMM 500 B (1 m / 3 m / 5 m) | 88→88% / 84→84% / 82→82% | Unchanged in each run | 0 | -193→-619 / -835→-911 / -181→-1012 | 1.36–1.82 s |
| RFCOMM 1024 B (1 m / 3 m / 5 m) | 87→87% / 84→84% / 82→82% | Unchanged in each run | 0 | -175→-321 / -91→-662 / -295→-735 | 1.87–2.13 s |
| RFCOMM 2048 B (1 m / 3 m / 5 m) | 86→86% / 84→84% / 82→82% | Unchanged in each run | 0 | -269→-333 / -183→-267 / -277→-670 | 2.80–3.05 s |
| BLE 500 B (1 m / 3 m / 5 m) | 88→87% / 84→84% / 82→82% | 3260400→3260400 / -3705 / -3705 | 0 to -3,705 | -175→-127 / -172→-226 / -157→-145 | 25.68–27.66 s |
| BLE 1024 B (1 m / 3 m / 5 m) | 87→87% / 84→84% / 82→81% | -3705 / 0 / -3705 | 0 to -3,705 | -333→-199 / -178→-234 / -272→-129 | 49.36–51.95 s |
| BLE 2048 B (1 m / 3 m / 5 m) | 86→85% / 84→83% / 81→81% | -11115 / -7410 / -7410 | -7,410 to -11,115 | -193→-211 / -249→-137 / -206→-86 | 98.15–114.37 s |

**Important Observational Disclaimer:**
- These battery readings are **strictly observational** and are **not a controlled proof of energy efficiency** between RFCOMM and BLE.
- **Why:** (1) BLE chunked runs lasted **25.7–139.8 s** (keeping screen and CPU awake far longer) vs RFCOMM's **1.4–13.1 s**; (2) Android `BATTERY_PROPERTY_CHARGE_COUNTER` on the S23 updates in **~3,705 µAh** discrete hardware steps and `BATTERY_PROPERTY_CAPACITY` in `1%` steps; (3) `CURRENT_NOW` captures total phone draw (display, SoC, background services), not isolated Bluetooth radio current.

---

## 8. Issues Encountered & Resolutions

1. **Android 11 BLE Scan Returned Zero Devices:** Galaxy A50 (API 30) requires `ACCESS_FINE_LOCATION` and the system Location toggle ON for `BluetoothLeScanner`. **Resolution:** Declared `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`), requested it at runtime below API 31, and added a UI warning when Location is disabled.
2. **Android 13+ Deprecated GATT APIs:** Galaxy S23 uses API 33+ non-deprecated GATT byte-array overloads while Galaxy A50 uses legacy overloads. **Resolution:** Branched `writeCharacteristic`, `writeDescriptor`, `notifyCharacteristicChanged`, and `onCharacteristicChanged` on `Build.VERSION_CODES.TIRAMISU`.
3. **BLE 31-Byte Advertising Limit:** Including both a 128-bit Service UUID and device name in primary `AdvertiseData` exceeds 31 bytes. **Resolution:** Put `BLE_SERVICE_UUID` in the primary advertisement packet and device name in `scanResponse`.
4. **BLE Default MTU & Serialized Writes:** BLE drops concurrent writes without callback gating and defaults to 23-byte MTU. **Resolution:** Implemented `requestMtu(512)`, `BleFramer`/`BleReassembler` 20-byte fallback chunking, and `CountDownLatch` sequencing on `onCharacteristicWrite`/`onNotificationSent`.
5. **Large-Message Verification & Retransmission Timing:** At weak BLE RSSI (`-96 dBm` in `ac1cf650`) and heavy 2 KB RFCOMM bursts (`4544efa0`), packet timeouts occurred. **Resolution:** Application-level `C|` chunking + CRC32 validation + `maxRetries` retransmission recovered `100/100` messages cleanly (note: in `ac1cf650`, a delayed ACK arriving right after retry attempt 2 reset `lastAttemptSentNanoTime` produced `min_rtt_ms = 1.37 ms`).
6. **CSV Re-Export After Switching Transport Chip:** Exporting CSV after switching the UI chip to BLE without running a new test (`ble .csv` on host) combined the previous RFCOMM session with BLE's `517` MTU readout; that duplicate export was excluded from `results/`.

---

## 9. Build & Unit Test Verification

Verified cleanly in the SHA-256 clone via:
```bat
gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest --console=plain
```
- **Result:** `BUILD SUCCESSFUL in 3m 24s` (`43 actionable tasks: 43 executed`).
- **Unit Tests:** **20 passed, 0 failed, 0 skipped**:
  - `BleFramingUnitTest`: 5 passed
  - `ChunkProtocolUnitTest`: 8 passed
  - `TestLabUnitTest`: 6 passed
  - `ExampleUnitTest`: 1 passed
