# Bluetooth Prototype Experiment Summary (100 B, 500 B, 1 KB, 2 KB)

- **Sender:** Samsung Galaxy S23 (`Preksha's S23`, `samsung SM-S911B`, `Android 17 (API 37)`)
- **Receiver:** Samsung Galaxy A50 (`Paramesh's A50`, Android 11 / API 30)
- **Messages per run:** 100 | **Inter-message delay:** 50 ms | **ACK timeout:** 3000 ms
- **Chunk payload size (500 B / 1 KB / 2 KB):** 128 B | **BLE MTU (Phase 4):** 517 B
- **Distances tested:** 1 m, 3 m, 5 m (`7 m` and `10 m` not tested; `max_verified_distance_m` not recorded in CSVs)
- **Total raw CSV datasets packaged:** 28 files (6 baseline 100 B + 18 primary 500 B/1 KB/2 KB + 4 repeat/retry runs)

---

## 100-Byte Baseline Results (Single-Frame Protocol)

| Transport | Distance | Session ID | CSV File | Sent / ACKed | Avg RTT | Median RTT | Min RTT | Max RTT | Est. One-Way (`RTT/2`, estimate) |
| :--- | :---: | :---: | :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| Classic RFCOMM | 1 m | `336fc2f5` | `rfcomm_1m_336fc2f5.csv` | 100 / 100 | 38.73 ms | 31.09 ms | 15.78 ms | 113.02 ms | 19.36 ms |
| Classic RFCOMM | 3 m | `68e40798` | `rfcomm_3m_68e40798.csv` | 100 / 100 | 45.42 ms | 36.19 ms | 13.85 ms | 126.53 ms | 22.71 ms |
| Classic RFCOMM | 5 m | `9f28186a` | `rfcomm_5m_9f28186a.csv` | 100 / 100 | 30.07 ms | 20.73 ms | 11.04 ms | 247.72 ms | 15.04 ms |
| BLE GATT | 1 m | `986de850` | `ble_1m_986de850.csv` | 100 / 100 | 63.92 ms | 65.63 ms | 42.34 ms | 92.92 ms | 31.96 ms |
| BLE GATT | 3 m | `27565864` | `ble_3m_27565864.csv` | 100 / 100 | 65.00 ms | 60.72 ms | 38.60 ms | 100.50 ms | 32.50 ms |
| BLE GATT | 5 m | `f199c916` | `ble_5m_f199c916.csv` | 100 / 100 | 65.49 ms | 61.05 ms | 46.07 ms | 111.43 ms | 32.75 ms |

---

## 500-Byte, 1-KB (1024 B), and 2-KB (2048 B) Chunked Results

| Transport | Payload | Distance | Session ID | CSV File | Reconstructed | Retries | Avg RTT | Median RTT | Min / Max RTT | Duration | Battery (S23) | Charge Delta |
| :--- | :---: | :---: | :---: | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| RFCOMM | 500 B | 1 m | `6bf920af` | `rfcomm_500b_1m_6bf920af.csv` | 100 / 100 | 0 | 44.49 ms | 39.49 ms | 19.81 / 136.53 ms | 1,749 ms | 88% → 88% | 0 µAh |
| BLE | 500 B | 1 m | `5bb09f6e` | `ble_500b_1m_5bb09f6e.csv` | 100 / 100 | 0 | 244.83 ms | 240.66 ms | 232.75 / 299.75 ms | 25,677 ms | 88% → 87% | 0 µAh |
| RFCOMM | 500 B | 3 m | `1c400050` | `rfcomm_500b_3m_1c400050.csv` | 100 / 100 | 0 | 46.91 ms | 42.33 ms | 16.44 / 154.71 ms | 1,817 ms | 84% → 84% | 0 µAh |
| BLE | 500 B | 3 m | `b103cdb1` | `ble_500b_3m_b103cdb1.csv` | 100 / 100 | 0 | 254.56 ms | 244.89 ms | 233.02 / 427.02 ms | 27,657 ms | 84% → 84% | -3,705 µAh |
| RFCOMM | 500 B | 5 m | `52a3c2cf` | `rfcomm_500b_5m_52a3c2cf.csv` | 100 / 100 | 0 | 54.46 ms | 42.93 ms | 20.00 / 238.72 ms | 1,360 ms | 82% → 82% | 0 µAh |
| BLE | 500 B | 5 m | `71f7dc32` | `ble_500b_5m_71f7dc32.csv` | 100 / 100 | 0 | 258.67 ms | 247.57 ms | 231.98 / 453.86 ms | 27,252 ms | 82% → 82% | -3,705 µAh |
| RFCOMM | 1024 B | 1 m | `14977234` | `rfcomm_1024b_1m_14977234.csv` | 100 / 100 | 0 | 63.81 ms | 53.62 ms | 29.73 / 196.35 ms | 1,997 ms | 87% → 87% | 0 µAh |
| BLE | 1024 B | 1 m | `fba3c59b` | `ble_1024b_1m_fba3c59b.csv` | 100 / 100 | 0 | 484.16 ms | 478.83 ms | 459.05 / 544.21 ms | 49,362 ms | 87% → 87% | -3,705 µAh |
| RFCOMM | 1024 B | 3 m | `955f94ce` | `rfcomm_1024b_3m_955f94ce.csv` | 100 / 100 | 0 | 79.02 ms | 72.27 ms | 41.68 / 240.99 ms | 1,873 ms | 84% → 84% | 0 µAh |
| BLE | 1024 B | 3 m | `c8c21f96` | `ble_1024b_3m_c8c21f96.csv` | 100 / 100 | 0 | 505.23 ms | 496.39 ms | 461.11 / 780.53 ms | 51,439 ms | 84% → 84% | 0 µAh |
| RFCOMM | 1024 B | 5 m | `d45729be` | `rfcomm_1024b_5m_d45729be.csv` | 100 / 100 | 0 | 99.45 ms | 83.38 ms | 33.88 / 229.82 ms | 2,127 ms | 82% → 82% | 0 µAh |
| BLE | 1024 B | 5 m | `9c299ec9` | `ble_1024b_5m_9c299ec9.csv` | 100 / 100 | 0 | 508.23 ms | 502.42 ms | 465.73 / 705.44 ms | 51,951 ms | 82% → 81% | -3,705 µAh |
| RFCOMM | 2048 B | 1 m | `52006603` | `rfcomm_2048b_1m_52006603.csv` | 100 / 100 | 0 | 344.01 ms | 318.14 ms | 176.18 / 553.45 ms | 2,952 ms | 86% → 86% | 0 µAh |
| BLE | 2048 B | 1 m | `6a133ade` | `ble_2048b_1m_6a133ade.csv` | 100 / 100 | 0 | 969.08 ms | 961.58 ms | 949.11 / 1021.62 ms | 98,150 ms | 86% → 85% | -11,115 µAh |
| RFCOMM | 2048 B | 3 m | `94e9cbd4` | `rfcomm_2048b_3m_94e9cbd4.csv` | 100 / 100 | 0 | 164.73 ms | 133.58 ms | 77.91 / 305.03 ms | 2,803 ms | 84% → 84% | 0 µAh |
| BLE | 2048 B | 3 m | `79109c68` | `ble_2048b_3m_79109c68.csv` | 100 / 100 | 0 | 984.05 ms | 978.88 ms | 939.56 / 1133.34 ms | 99,840 ms | 84% → 83% | -7,410 µAh |
| RFCOMM | 2048 B | 5 m | `0fdd3478` | `rfcomm_2048b_5m_0fdd3478.csv` | 100 / 100 | 0 | 251.03 ms | 237.71 ms | 186.71 / 458.14 ms | 3,052 ms | 82% → 82% | 0 µAh |
| BLE | 2048 B | 5 m | `7ff91dc3` | `ble_2048b_5m_7ff91dc3.csv` | 100 / 100 | 0 | 1135.93 ms | 1085.72 ms | 956.45 / 1926.74 ms | 114,371 ms | 81% → 81% | -7,410 µAh |

### Repeat / Diagnostic Runs Included
- `rfcomm_500b_1m_repeat_39df2be6.csv` (`39df2be6`, RFCOMM 500 B at 1 m, 0 retries, avg `42.63 ms`)
- `rfcomm_2048b_1m_retries_4544efa0.csv` (`4544efa0`, RFCOMM 2 KB at 1 m, **23 retries**, avg `1635.96 ms`, dur `13,073 ms`)
- `rfcomm_2048b_5m_repeat_eedcd91f.csv` (`eedcd91f`, RFCOMM 2 KB at 5 m, 0 retries, avg `1790.45 ms`, dur `8,427 ms`)
- `ble_2048b_5m_repeat_ac1cf650.csv` (`ac1cf650`, BLE 2 KB at 5 m, RSSI `-96 dBm`, **3 retries**, avg `1260.89 ms`, dur `139,821 ms`)

> **Notes:** Battery readings are observational S23 sender values only (not a controlled energy-efficiency proof). Cumulative `connection_attempts` (`5–26`) and `successful_connections` (`1–15`) in Phase 4 CSVs reflect session-wide UI link actions and are distinct from per-run message delivery (`100/100`).
