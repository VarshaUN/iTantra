# iTantra Large-Message, Range & Battery Performance Testing Guide

## 1. Architecture Overview

The **iTantra** Android app (`com.itantra.transceiver`) compares **Bluetooth Classic RFCOMM** and **BLE GATT** under a unified `BluetoothTransport` abstraction so both normal two-way messaging and **Bluetooth Test Lab** experiments use identical application-level framing, verification, and timing logic:

- **`BluetoothTransport.kt`:** Unified transport interface (`TransportMode.RFCOMM`, `TransportMode.BLE`), connection state (`DISCONNECTED`, `LISTENING`, `CONNECTING`, `CONNECTED`), `AckListener`, `ChunkAckListener`, `ProtocolReceiverHandler`, negotiated MTU query, and RSSI query.
- **`BluetoothManager.kt`:** Classic RFCOMM server/client implementation using `SERVICE_UUID = 8ce255c0-200a-11e0-ac64-0800200c9a66`, single-threaded `writeExecutor`, and `StreamLineDecoder` for reliable stream boundary framing across partial reads.
- **`BleManager.kt`:** BLE GATT Peripheral (`BluetoothGattServer` + `BluetoothLeAdvertiser`) and Central (`BluetoothLeScanner` + `BluetoothGatt` over `TRANSPORT_LE`) using dedicated UUIDs (`b7e60001-4a7d-4e20-9a11-8ce255c00001` service, `...0002` RX Write, `...0003` TX Notify + CCCD `0x2902`), `BleFramer`/`BleReassembler`, MTU negotiation (`requestMtu(512)`), and `CountDownLatch`-serialized GATT callbacks.
- **`TestProtocol.kt`:** Deterministic payload generator (`100 B`, `500 B`, `1 KB`, `2 KB`), `C|` chunk encoder/parser, CRC32 integrity verification (`java.util.zip.CRC32`), `ChunkReassemblerEngine`, `StreamLineDecoder`, `TestStatisticsCalculator`, and `TestLabCsvExporter`.
- **`BatteryMonitor.kt`:** Samples `android.os.BatteryManager` (`BATTERY_PROPERTY_CAPACITY`, `BATTERY_PROPERTY_CHARGE_COUNTER`, `BATTERY_PROPERTY_CURRENT_NOW`, plus voltage and temperature from `ACTION_BATTERY_CHANGED`) without fabricating unsupported properties.
- **`TestLabController.kt` & `TestLabScreen.kt`:** Background test orchestrator with configurable payload/chunk sizes, monotonic `SystemClock.elapsedRealtimeNanos()` timing, timeout/retransmission handling, live statistics, battery snapshots, range metadata, and Storage Access Framework CSV export.

---

## 2. Application-Level Chunking Design

Large test messages (`100 B`, `500 B`, `1024 B`, `2048 B`) are split at the application layer into ordered chunks before passing to RFCOMM or BLE:

```text
\u0002ITANTRA:C|<sessionId>|<seq>|<messageId>|<chunkIndex>|<totalChunks>|<totalMsgBytes>|<crc32Hex>|<chunkLen>|<chunkData>
```

Each chunk carries:
- **`messageId` & `sequenceNumber`:** Uniquely identifies the message within the active test session.
- **`chunkIndex` & `totalChunks`:** Zero-based chunk index (`0 .. totalChunks - 1`) and expected chunk count.
- **`totalMessageBytes` & `crc32Hex`:** Expected reconstructed byte size and 8-character hexadecimal CRC32 of the complete original payload.
- **`chunkLen` & `chunkData`:** Exact UTF-8 byte count and deterministic slice (`ITANTRA:<messageId>:0123456789ABCDEF...`).

### Receiver Validation & ACK Frame
`ChunkReassemblerEngine` buffers chunks by `messageId` (supporting multiple simultaneous in-flight message IDs) and detects:
- **Duplicate chunks** (`chunks[chunkIndex]` already populated)
- **Out-of-order chunks** (`chunkIndex != nextContiguousIndex`)
- **Missing chunks & incomplete timeouts** (`expireIncomplete()`)
- **Length & CRC32 validation** once all `totalChunks` arrive (`reassemblyNanos` measured from first chunk arrival to CRC completion on the receiver's monotonic clock).

Only after complete reassembly and CRC32 verification does the receiver transmit the `K|` ACK:
```text
\u0002ITANTRA:K|<sessionId>|<seq>|<messageId>|<OK|CRC_FAIL>|<receivedChunks>|<duplicateChunks>|<outOfOrderChunks>|<missingChunks>|<reassemblyNanos>
```
Locally queued or sent chunks are **never** counted as delivered until the sender receives a matching `OK` `ChunkAck`. Duplicate ACKs are ignored.

---

## 3. RFCOMM vs BLE Transport Behaviour

| Aspect | Classic RFCOMM (`BluetoothManager`) | BLE GATT (`BleManager`) |
| :--- | :--- | :--- |
| **Underlying Link** | BR/EDR L2CAP/RFCOMM byte stream | LE ATT / GATT attributes |
| **Framing** | `StreamLineDecoder` reads raw `InputStream` bytes into `\n`-delimited lines across partial reads and coalesced frames | `BleFramer` splits each line into `(negotiatedMtu - 3)` chunks (20-byte fallback at MTU 23); `BleReassembler` buffers until `\n` |
| **Write Sequencing** | Serialized `OutputStream.write` + `flush` on `streamWriteLock` | One in-flight ATT write or notification at a time (`CountDownLatch` awaits `onCharacteristicWrite` / `onNotificationSent`) |
| **MTU** | Stream-based (no ATT MTU limit; `N/A`) | Negotiated dynamically via `requestMtu(512)` and recorded per session (`negotiated_mtu`) |
| **Fair Comparison** | Configurable `chunkPayloadSize` lets both RFCOMM and BLE transmit identical application chunk sizes | Same `chunkPayloadSize` input; BLE transparently segments over the actual ATT MTU |

---

## 4. Test Setup

- **Devices:** Samsung Galaxy S23 (Sender / Central) and Samsung Galaxy A50 running Android 11 / API 30 (Receiver / Peripheral).
- **Permissions:**
  - Android 12+ (API 31+): `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_ADVERTISE`.
  - Android 11 and below (API ≤ 30, including Galaxy A50): `BLUETOOTH`, `BLUETOOTH_ADMIN`, `ACCESS_FINE_LOCATION`, and system **Location** toggle enabled for BLE scanning.
- **Setup Steps:**
  1. Build and install the debug APK (`gradlew.bat :app:assembleDebug`).
  2. For **RFCOMM**, pair both phones in Android Bluetooth settings, select **RFCOMM**, tap **START RECEIVER** on Phone B, and **CONNECT** from Phone A.
  3. For **BLE**, select **BLE**, tap **START BLE SERVER** on Phone B, tap **SCAN BLE DEVICES** on Phone A, select Phone B, and tap **CONNECT**.

---

## 5. Testing Methodology (Fair Comparison Protocol)

To compare RFCOMM and BLE fairly across payload sizes (`100 B`, `500 B`, `1 KB`, `2 KB`):
1. Keep the **same payload size**, **chunk payload size** (e.g., `128 B` or `20 B`), **message count** (e.g., `100` messages), **inter-message delay** (`50 ms`), **ACK timeout** (`3000 ms`), and **max retries** (`1`) for both transports.
2. All timing uses `SystemClock.elapsedRealtimeNanos()` on the sender for **RTT** (`message ACK arrival - last attempt send start`) and on the receiver for **reassembly duration** (`last chunk - first chunk`).
3. **RTT vs One-Way Latency:** RTT is directly measured round-trip time. `RTT / 2` is reported strictly as an **estimated** one-way latency assuming symmetric link delays.

---

## 6. Range Measurement Procedure

1. Mark physical separation distances: **1 m**, **3 m**, **5 m**, **7 m**, and **10 m** (line of sight).
2. Enter the measured distance in **Distance (m)** (or use the preset chips) before starting each run.
3. Record whether the connection succeeds (`connectionAttempts`, `successfulConnections`), any mid-test drops (`disconnectionsDuringTest`), BLE **RSSI** (when available), and messages delivered.
4. Only after verifying stable completion at a distance should the tester manually enter **Max verified (m)**. Do not assume higher distances will succeed.

---

## 7. Battery Measurement Procedure & Limitations

To make battery drain observable across transports:
1. Use the **same phone**, **same starting battery range** (e.g., 80–90%, unplugged), **same screen-on state and brightness**, and **similar background apps** closed.
2. Use larger repeated message batches (e.g., `200`–`500` messages of `1 KB` or `2 KB`) and check **Battery Measurement Status** before and after the run.
3. **Android Battery Measurement Limitations:**
   - `BATTERY_PROPERTY_CAPACITY` updates in integer `1%` steps, which is too coarse to measure per-message energy on short 100-message runs.
   - `BATTERY_PROPERTY_CHARGE_COUNTER` (µAh) and `BATTERY_PROPERTY_CURRENT_NOW` (µA) depend on OEM fuel-gauge hardware/kernel support and sampling cadence; unsupported values are recorded as `Unavailable` / empty in CSV and are never fabricated.
   - Instantaneous `current_now` reflects total device draw (CPU + screen + radio), not isolated Bluetooth radio current.

---

## 8. Experimental Status

- **Baseline 100-byte single-frame experiments (1 m, 3 m, 5 m):** Completed previously on Galaxy S23 & Galaxy A50 (see `prototypes/bluetooth/`).
- **Large-message (500 B, 1 KB, 2 KB), chunked-transmission, extended-range (7 m, 10 m), and battery comparison experiments:** **Pending physical execution on both phones.** No simulated or fabricated experimental numbers are included here.

---

## 9. CSV Field Descriptions

The primary summary row in exported CSV files records:

| Column | Description |
| :--- | :--- |
| `timestamp` | UTC ISO-8601 start timestamp |
| `transport_mode` | `Classic RFCOMM` or `BLE` |
| `device_model` | Sender hardware model |
| `android_version` | Sender Android release & API level |
| `distance_m` | Manually entered test distance in metres |
| `payload_size_bytes` | Configured message payload size (`100`, `500`, `1024`, `2048`) |
| `chunk_payload_size` | Configured application chunk payload size in bytes |
| `negotiated_mtu` | Actual negotiated BLE ATT MTU (empty for RFCOMM) |
| `message_count` | Configured message count for the run |
| `successful_messages` | Messages fully reassembled and CRC32-verified |
| `failed_messages` | Send failures, CRC mismatches, or timed-out messages |
| `delivery_percentage` | `successful_messages * 100 / attempted_messages` |
| `missing_chunks` | Total missing chunks across incomplete/failed messages |
| `duplicate_chunks` | Receiver-detected duplicate chunk arrivals |
| `out_of_order_chunks` | Receiver-detected out-of-order chunk arrivals |
| `retransmissions` | Sender retransmission count after timeout |
| `timeout_count` | Messages exhausting retries without a valid ACK |
| `checksum_failures` | Messages failing CRC32 or reconstructed length verification |
| `average_rtt_ms` | Mean message RTT (ms) |
| `median_rtt_ms` | Median message RTT (ms) |
| `min_rtt_ms` | Minimum message RTT (ms) |
| `max_rtt_ms` | Maximum message RTT (ms) |
| `total_duration_ms` | Total test session wall duration (`elapsedRealtimeNanos`) |
| `battery_level_before` / `battery_level_after` | Battery percentage (`%`) sampled before and after run |
| `charge_counter_before_uah` / `charge_counter_after_uah` | `BATTERY_PROPERTY_CHARGE_COUNTER` (µAh), empty if unsupported |
| `current_before_ua` / `current_after_ua` | `BATTERY_PROPERTY_CURRENT_NOW` (µA), empty if unsupported |

A secondary per-message table (`session_id`, `sequence_number`, `message_id`, `payload_size_bytes`, `total_chunks`, `attempts`, `send_status`, `ack_status`, `reconstructed`, `checksum_valid`, `rtt_ms`, `chunk_tx_ms`, `reassembly_ms`, `missing_chunks`, `duplicate_chunks`, `out_of_order_chunks`) and `additional_metric` block (`rssi_dbm`, `connection_attempts`, `successful_connections`, `disconnections_during_test`, `max_verified_distance_m`, `avg_tx_time_per_message_ms`, `total_chunk_tx_ms`, `avg_reassembly_ms`, voltage, temperature) follow in the same CSV file.

---

## 10. Reproducing & Verifying Locally

Run the Gradle build and unit tests in `C:\Users\Hp\AndroidStudioProjects\iTantra`:
```bat
gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest --console=plain
```
