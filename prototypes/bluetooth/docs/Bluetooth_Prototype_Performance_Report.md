# iTantra Bluetooth Prototype Performance Report

## 1. Project Overview

**Project Name:** iTantra (`com.itantra.transceiver`)  
**Prototype Purpose:** Validate reliable, offline, peer-to-peer text and structured packet transport between two physical Android smartphones without Wi-Fi, cellular data, or internet infrastructure.

The iTantra application is an offline semantic transceiver designed to exchange messages directly between nearby mobile devices. Before integrating higher-level semantic encoding or audio pipelines, this prototype establishes and benchmarks the underlying short-range wireless transport layer using two Android Bluetooth transports:

1. **Bluetooth Classic RFCOMM (Serial Port Profile / SPP):** A connection-oriented, stream-based byte transport over BR/EDR (`BluetoothServerSocket` / `BluetoothSocket`). Once paired and connected, RFCOMM provides a continuous bidirectional byte stream well suited for low-latency text and frame transmission.
2. **Bluetooth Low Energy (BLE) GATT (Generic Attribute Profile):** A packet-oriented, attribute-based transport over LE (`BluetoothGattServer` / `BluetoothGatt`). One device acts as a Peripheral advertising a custom GATT service, while the other acts as a Central scanning, connecting over `TRANSPORT_LE`, subscribing to notifications via the Client Characteristic Configuration Descriptor (CCCD), and exchanging chunked frames over RX Write and TX Notify characteristics.

By supporting both transports behind a unified `BluetoothTransport` abstraction and benchmarking them via an in-app **Bluetooth Test Lab**, this prototype establishes baseline delivery reliability, round-trip latency (RTT), and short-range behaviour for the broader iTantra system.

---

## 2. Hardware and Software Setup

### Test Hardware
- **Sender Device (Central / Client in recorded tests):** Samsung Galaxy S23 (`Preksha's S23` in exported CSV logs)
- **Receiver Device (Server / Peripheral in recorded tests):** Samsung Galaxy A50 (`Paramesh's A50` in exported CSV logs), running **Android 11 (API 30)** with BLE hardware support (`android.hardware.bluetooth_le = true`)

### Software Stack
- **IDE:** Android Studio (`2026.1.4`)
- **Language:** Kotlin (`2.2.10`)
- **UI Framework:** Jetpack Compose (Material 3, Compose BOM `2026.02.01`)
- **Build System:** Android Gradle Plugin (`9.4.0`), Gradle Wrapper (`9.6.0`), `compileSdk = 37`, `targetSdk = 37`, `minSdk = 24`
- **Platform APIs:** Android Bluetooth Classic (`BluetoothAdapter`, `BluetoothServerSocket`, `BluetoothSocket`) and Android BLE (`BluetoothLeAdvertiser`, `BluetoothLeScanner`, `BluetoothGattServer`, `BluetoothGatt`)

### Android Permissions (`AndroidManifest.xml` & Runtime)
- **Legacy / Android 11 and below (API ≤ 30):**
  - `android.permission.BLUETOOTH` (`maxSdkVersion="30"`)
  - `android.permission.BLUETOOTH_ADMIN` (`maxSdkVersion="30"`)
  - `android.permission.ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`)
- **Android 12 and above (API 31+):**
  - `android.permission.BLUETOOTH_CONNECT`
  - `android.permission.BLUETOOTH_SCAN` (`android:usesPermissionFlags="neverForLocation"`)
  - `android.permission.BLUETOOTH_ADVERTISE`
- **Hardware feature declarations:**
  - `<uses-feature android:name="android.hardware.bluetooth" android:required="true" />`
  - `<uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />`

#### Android 11 Location Requirement for BLE Scanning
On the **Samsung Galaxy A50 (Android 11 / API 30)** and other Android 6–11 devices, `BluetoothLeScanner.startScan()` requires **both** `ACCESS_FINE_LOCATION` granted at runtime **and** the system **Location** toggle enabled in Quick Settings/System Settings; otherwise BLE scans return zero devices. On Android 12+ devices, `BLUETOOTH_SCAN` with `neverForLocation` avoids requiring location permission.

### Installation and Execution Instructions
1. Build the debug APK from the repository root:
   ```bat
   gradlew.bat :app:assembleDebug
   ```
   (Or run `prototypes\bluetooth\scripts\build.bat`.)
2. Install the APK (`app\build\outputs\apk\debug\app-debug.apk`) on both physical phones via Android Studio (**Run**) or ADB:
   ```bat
   adb -s <SENDER_SERIAL> install -r app\build\outputs\apk\debug\app-debug.apk
   adb -s <RECEIVER_SERIAL> install -r app\build\outputs\apk\debug\app-debug.apk
   ```
3. Launch **iTantra** on both phones and accept the requested Bluetooth (and Location on Android ≤ 11) runtime permissions.

#### Running in Classic RFCOMM Mode
1. Enable **Bluetooth** on both phones and pair them once via Android **Settings → Bluetooth**.
2. In iTantra's **Transceiver** tab, select **Classic RFCOMM** on both phones.
3. On the receiver phone (Galaxy A50), tap **START RECEIVER**.
4. On the sender phone (Galaxy S23), tap **REFRESH PAIRED DEVICES**, select the receiver under **Paired devices**, and tap **CONNECT**.

#### Running in BLE Mode
1. Enable **Bluetooth** on both phones (and ensure **Location** is ON for any Android ≤ 11 device).
2. In iTantra's **Transceiver** tab, select **BLE** on both phones.
3. On the peripheral/receiver phone (Galaxy A50), tap **START BLE SERVER**.
4. On the central/sender phone (Galaxy S23), tap **SCAN BLE DEVICES**, select the discovered peer under **Discovered BLE devices**, and tap **CONNECT**.

---

## 3. Implementation Details

All Bluetooth and Test Lab components live in package `com.itantra.transceiver`:

| File | Responsibility |
| :--- | :--- |
| `BluetoothTransport.kt` | Defines `TransportMode` (`RFCOMM`, `BLE`), `TransportConnectionState` (`DISCONNECTED`, `LISTENING`, `CONNECTING`, `CONNECTED`), and the shared `BluetoothTransport` interface (`Listener`, `AckListener`, lifecycle, and synchronous/async send methods). |
| `BluetoothManager.kt` | Implements `BluetoothTransport` for Bluetooth Classic RFCOMM using `SERVICE_UUID = 8ce255c0-200a-11e0-ac64-0800200c9a66`. Manages `BluetoothServerSocket` (`listenUsingRfcommWithServiceRecord`) and `BluetoothSocket` (`createRfcommSocketToServiceRecord`) on `ioExecutor`, ordered UTF-8 line writes on a single-threaded `writeExecutor` protected by `streamWriteLock`, and session isolation via `sessionGeneration`. |
| `BleManager.kt` | Implements `BluetoothTransport` for BLE Peripheral/GATT Server and Central/GATT Client using dedicated GATT UUIDs, `BleFramer`, `BleReassembler`, `requestMtu(512)`, serialized GATT writes/notifications (`CountDownLatch`), and API 33+ vs legacy GATT branching. |
| `TestProtocol.kt` | Defines the `\u0002ITANTRA:` wire protocol (`T\|` test frames padded to exact target byte lengths and `A\|` ACK frames), `TestStatisticsCalculator`, and `TestLabCsvExporter`. |
| `TestLabController.kt` | Runs non-overlapping performance tests on a dedicated background `ExecutorService`, captures monotonic timestamps with `SystemClock.elapsedRealtimeNanos()`, deduplicates ACKs, expires timed-out messages, aborts cleanly on disconnection, and emits coalesced `TestLabSnapshot` updates to Compose. |
| `TestLabScreen.kt` | Jetpack Compose UI for the **Bluetooth Test Lab** tab: test configuration inputs, **START TEST** / **STOP TEST** / **RESET RESULTS** / **EXPORT CSV** buttons, results dashboard, and recent packet log. |
| `MainActivity.kt` | Hosts the **Transceiver** and **Bluetooth Test Lab** tabs, transport selector (`Classic RFCOMM` / `BLE`), runtime permissions for Android ≤ 11 and Android 12+, Bluetooth enable prompt, and Storage Access Framework CSV export (`ActivityResultContracts.CreateDocument("text/csv")`). |
| `AndroidManifest.xml` | Declares Bluetooth hardware features and API-scoped Bluetooth and location permissions. |
| `BleFramingUnitTest.kt` | JVM unit tests for distinct UUIDs, 100-byte chunking at default MTU 23 (20-byte chunks), split multi-byte UTF-8 reassembly, coalesced lines, buffer clearing, and MTU 512 framing. |
| `TestLabUnitTest.kt` | JVM unit tests for 100-byte protocol integrity validation, chat isolation, ACK parsing, min/max/avg/median RTT, `RTT / 2` estimate, duplicate/stale ACK rejection, send failure vs timeout handling, and CSV formatting. |

### BLE Service & Characteristic UUIDs
`BleManager.kt` uses dedicated UUIDs separate from RFCOMM's `SERVICE_UUID`:
- **BLE Service UUID:** `b7e60001-4a7d-4e20-9a11-8ce255c00001`
- **RX Write Characteristic UUID (Client → Server):** `b7e60001-4a7d-4e20-9a11-8ce255c00002` (`PROPERTY_WRITE | PROPERTY_WRITE_NO_RESPONSE`)
- **TX Notify Characteristic UUID (Server → Client):** `b7e60001-4a7d-4e20-9a11-8ce255c00003` (`PROPERTY_NOTIFY`)
- **CCCD Descriptor UUID:** `00002902-0000-1000-8000-00805f9b34fb`

### Messaging, Chunking, Notifications & ACK Mechanics
- **Advertising & Discovery:** `BleManager.startServer()` places only `BLE_SERVICE_UUID` in the primary advertisement packet and the device name in the scan response to remain within the 31-byte BLE advertising limit. `startScan()` filters by `BLE_SERVICE_UUID` in `SCAN_MODE_LOW_LATENCY`.
- **Connection & CCCD Handshake:** The Central connects via `device.connectGatt(..., BluetoothDevice.TRANSPORT_LE)`, requests MTU `512`, discovers services, enables local notifications (`setCharacteristicNotification`), and writes `ENABLE_NOTIFICATION_VALUE` to the CCCD. Both sides transition to `CONNECTED` only after CCCD subscription succeeds.
- **Chunking & Reassembly (`BleFramer` / `BleReassembler`):** Outgoing messages are encoded as UTF-8 bytes terminated by `\n` (`0x0A`) and split into slices of `(mtu - 3).coerceAtLeast(20)` bytes. Even if MTU remains at the 23-byte default (20-byte payload), a 100-byte test message + `\n` (101 bytes) transmits across six chunks (`5 × 20 + 1` bytes). `BleReassembler` buffers raw bytes until `\n` before decoding UTF-8, preserving multi-byte UTF-8 sequences split across chunks.
- **Serialized GATT Queue:** Android BLE allows one in-flight GATT write/notification at a time. `BleManager.sendFramedLineInternal` acquires `writeLock` and awaits a `CountDownLatch` completed by `onCharacteristicWrite` (Client) or `onNotificationSent` (Server) before transmitting the next chunk.
- **ACK & Test Lab Protocol Isolation:** `TestProtocol` prefixes test frames with non-printable STX (`\u0002ITANTRA:T|<sessionId>|<seq>|<messageId>|<payloadBytes>|<padding>`) and ACKs with `\u0002ITANTRA:A|<sessionId>|<seq>|<messageId>`. Incoming reader callbacks check `TestProtocol.isProtocolFrame(line)`:
  - Valid test frames trigger an automatic ACK on `writeExecutor` without appearing in chat.
  - Malformed or truncated test frames are discarded without an ACK.
  - Matching ACKs invoke `AckListener` directly on the background reader/GATT callback thread (avoiding main-thread `Handler` jitter) and are deduplicated by `(sessionId, sequenceNumber, messageId)`.
- **Disconnection & Reconnection:** Both `BluetoothManager` and `BleManager` track `sessionGeneration` so disconnecting or switching transports cleans up sockets/GATT handles without race conditions. In server/peripheral mode, remote disconnection automatically returns the receiver to `LISTENING` so the sender can reconnect. If a connection drops mid-test, `TestLabController.onConnectionLost()` aborts the run and marks pending packets as failed/cancelled.
- **CSV Export:** `TestLabCsvExporter` serializes per-message rows (`session_id`, `transport_mode`, `local_device`, `remote_device`, `configured_size_bytes`, `actual_size_bytes`, `distance_m`, `delay_ms`, `sequence_number`, `message_id`, `send_status`, `ack_status`, `rtt_ms`) and summary metrics, saved via Android's Storage Access Framework (`CreateDocument("text/csv")`) on a background executor.

---

## 4. Experimental Methodology

- **Devices:** Two physical Android phones—Samsung Galaxy S23 (`Preksha's S23`, sender) and Samsung Galaxy A50 running Android 11 (`Paramesh's A50`, receiver).
- **Transports Tested:** Bluetooth Classic RFCOMM and BLE GATT.
- **Test Parameters:**
  - Payload size: `100` bytes
  - Messages per run: `100`
  - Inter-message delay: `50 ms`
  - ACK timeout: `3000 ms`
  - Distances tested: `1 m`, `3 m`, and `5 m` (manually measured)
- **Measurement:** For each test message, `TestLabController` recorded `SystemClock.elapsedRealtimeNanos()` immediately before transmitting the frame and computed RTT when the matching ACK arrived. Unsynchronized device wall clocks were not compared.
- **Dataset Scope:** The recorded dataset contains **six performance runs**: **three RFCOMM runs** (1 m, 3 m, 5 m) and **three BLE runs** (1 m, 3 m, 5 m).
- **Connection Attempts Note:** The exact number of initial connection attempts prior to each completed run was **not separately logged**.

---

## 5. RFCOMM Performance Results

| Distance | Messages | Successful ACKs | Delivery | Average RTT | Median RTT | Minimum RTT | Maximum RTT |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| 1 m | 100 | 100 | 100% | 38.73 ms | 31.09 ms | 15.78 ms | 113.02 ms |
| 3 m | 100 | 100 | 100% | 45.42 ms | 36.19 ms | 13.85 ms | 126.53 ms |
| 5 m | 100 | 100 | 100% | 30.07 ms | 20.73 ms | 11.04 ms | 247.72 ms |

*(Recorded sessions: `336fc2f5` at 1 m, `68e40798` at 3 m, and `9f28186a` at 5 m.)*

---

## 6. BLE Performance Results

| Distance | Messages | Successful ACKs | Delivery | Average RTT | Median RTT | Minimum RTT | Maximum RTT |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| 1 m | 100 | 100 | 100% | 63.92 ms | 65.63 ms | 42.34 ms | 92.92 ms |
| 3 m | 100 | 100 | 100% | 65.00 ms | 60.72 ms | 38.60 ms | 100.50 ms |
| 5 m | 100 | 100 | 100% | 65.49 ms | 61.05 ms | 46.07 ms | 111.43 ms |

*(Recorded sessions: `986de850` at 1 m, `27565864` at 3 m, and `f199c916` at 5 m.)*

---

## 7. Connection Reliability

- Both **Classic RFCOMM** and **BLE GATT** successfully established physical wireless links between the Samsung Galaxy S23 and Samsung Galaxy A50.
- Bidirectional (two-way) normal text messaging was verified over both RFCOMM and BLE, alongside disconnect and reconnect flows.
- All six recorded Test Lab runs completed with **100/100** acknowledged messages:
  - **Total messages tested:** 600
  - **Total acknowledged messages:** 600
  - **Recorded performance-run success:** 6/6 completed performance runs *(Note: 6/6 refers strictly to the six completed 100-message test runs, not initial connection-attempt counts, which were not separately logged.)*
- Successful ACK delivery is the measured application-layer reliability metric under these controlled test conditions; it is not a guarantee of zero packet loss under every possible radio environment or longer burst configuration.

---

## 8. Delivery Time and Performance Comparison

### Combined Comparison Table

| Distance | RFCOMM Avg RTT | BLE Avg RTT | RFCOMM Median RTT | BLE Median RTT | RFCOMM Min / Max RTT | BLE Min / Max RTT | RFCOMM Est. One-Way (`RTT/2`, estimate) | BLE Est. One-Way (`RTT/2`, estimate) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| 1 m | 38.73 ms | 63.92 ms | 31.09 ms | 65.63 ms | 15.78 / 113.02 ms | 42.34 / 92.92 ms | 19.37 ms | 31.96 ms |
| 3 m | 45.42 ms | 65.00 ms | 36.19 ms | 60.72 ms | 13.85 / 126.53 ms | 38.60 / 100.50 ms | 22.71 ms | 32.50 ms |
| 5 m | 30.07 ms | 65.49 ms | 20.73 ms | 61.05 ms | 11.04 / 247.72 ms | 46.07 / 111.43 ms | 15.04 ms | 32.75 ms |
| **Mean Across 3 Distances** | **38.07 ms** | **64.80 ms** | — | — | — | — | **19.04 ms** | **32.40 ms** |

*(CSV per-run estimates report `round(avg_rtt_ms / 2)`: 19.36 ms, 22.71 ms, 15.04 ms for RFCOMM; 31.96 ms, 32.50 ms, 32.75 ms for BLE. Note that `RTT / 2` is strictly an **estimate** assuming symmetric forward and reverse link delays. All direct latency measurements in this prototype are **round-trip time (RTT)** measured on the sender's monotonic clock.)*

### Findings
- **RFCOMM Mean Average RTT:** `(38.73 + 45.42 + 30.07) / 3 ≈ 38.07 ms`
- **BLE Mean Average RTT:** `(63.92 + 65.00 + 65.49) / 3 ≈ 64.80 ms`
- **Classic RFCOMM achieved lower average and median RTT** at every tested distance (roughly 26.73 ms lower mean RTT overall). RFCOMM streams directly over BR/EDR L2CAP/RFCOMM once connected, avoiding BLE ATT Write Request / Response + GATT Notification scheduling across fixed BLE connection intervals.
- **BLE exhibited tighter tail bounds and consistent averages across distances** (`63.92 ms` → `65.00 ms` → `65.49 ms`, max RTT `92.92–111.43 ms`), whereas RFCOMM showed lower typical latency (minimums `11.04–15.78 ms`) alongside occasional larger tail spikes (up to `247.72 ms` at 5 m).

---

## 9. Communication Range

- Both Classic RFCOMM and BLE successfully completed 100-message acknowledged runs at **1 m**, **3 m**, and **5 m**.
- The demonstrated reliable communication range in these experiments is **at least 5 metres** for both transports.
- The **maximum possible communication range was not established**; 5 metres is simply the farthest distance tested in this dataset.

---

## 10. Issues and Limitations

1. **Android 11 BLE Location Requirement:** BLE scanning on the Android 11 Galaxy A50 failed to discover peers until `ACCESS_FINE_LOCATION` was granted and the device Location toggle was enabled.
2. **OS-Split Bluetooth Permissions:** Android 11 and below (`BLUETOOTH`, `BLUETOOTH_ADMIN`, `ACCESS_FINE_LOCATION`) vs Android 12+ (`BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN`, `BLUETOOTH_ADVERTISE`) required version-branched manifest and runtime permission handling.
3. **Higher BLE Protocol Complexity:** BLE required a custom GATT service, CCCD subscription handshake, MTU negotiation, packet chunking/reassembly, serialized callback waiting (`CountDownLatch`), and API 33+ vs legacy GATT overloads.
4. **Per-Message RTT Variance:** Individual message RTT varied within each run; notably, the 5 m RFCOMM run recorded a maximum RTT spike of `247.72 ms` despite a `20.73 ms` median RTT.
5. **Limited Device Diversity:** Only two phone models (Samsung Galaxy S23 and Samsung Galaxy A50) were tested.
6. **Single Run Per Condition:** Only one recorded 100-message run per transport at each of the three distances (`1 m`, `3 m`, `5 m`) is available in the dataset.
7. **Untested Range & Interference Limits:** Maximum range beyond 5 m and behaviour in crowded 2.4 GHz radio environments remain untested.
8. **Missing Connection-Attempt Telemetry:** Exact counts of initial connection attempts before each successful session were not logged separately.

---

## 11. Conclusion

Both Bluetooth Classic RFCOMM and BLE GATT are viable offline transports for the iTantra Android prototype, achieving **100% ACK delivery across all 600 test messages (6/6 runs)** up to at least **5 metres** between a Samsung Galaxy S23 and a Samsung Galaxy A50.

- **Classic RFCOMM** is well suited as the primary high-responsiveness transport for interactive text and larger payloads due to its lower mean RTT (`38.07 ms` vs `64.80 ms`), simpler stream model, and zero ATT packetization overhead.
- **BLE GATT** provides a modern low-energy alternative with consistent latency across 1–5 m (`63.92–65.49 ms` average RTT) and broad compatibility with future low-power accessories or beacon discovery, at the cost of higher protocol complexity and connection-interval RTT overhead.

---

## 12. Future Improvements

1. Conduct repeated performance runs per distance (e.g., 5–10 runs per condition) to quantify run-to-run variance and confidence intervals.
2. Test communication distances beyond 5 m (10 m, 15 m, 20 m+, line-of-sight and obstructed/non-line-of-sight).
3. Test across additional Android OEMs and OS versions (Android 8–16+).
4. Evaluate throughput, packet loss, and RTT under heavy 2.4 GHz Wi-Fi/Bluetooth interference.
5. Profile battery and radio power consumption comparing Classic RFCOMM vs BLE during idle listening and continuous transmission.
6. Add stress tests for rapid BLE reconnection cycles, background/foreground service operation, and larger payload sizes.
