# Bluetooth Prototype Experiment Summary

## Test Configuration
- **Sender Device:** Samsung Galaxy S23 (`Preksha's S23`)
- **Receiver Device:** Samsung Galaxy A50, Android 11 (`Paramesh's A50`)
- **Payload Size:** 100 bytes
- **Messages per Run:** 100
- **Inter-message Delay:** 50 ms
- **ACK Timeout:** 3000 ms
- **Distances Tested:** 1 m, 3 m, 5 m
- **Total Runs:** 6 (3 RFCOMM runs, 3 BLE runs)
- **Total Messages / ACKs:** 600 / 600 (100% acknowledged across all 6 completed runs)
- **Note:** Initial connection-attempt counts prior to each run were not separately logged.

---

## Combined RFCOMM vs BLE Comparison Table

| Transport | Distance | Session ID | Source CSV File | Messages | Successful ACKs | Delivery | Avg RTT | Median RTT | Min RTT | Max RTT | Est. One-Way (`RTT/2`, estimate) |
| :--- | :---: | :---: | :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| Classic RFCOMM | 1 m | `336fc2f5` | `rfcomm_1m_336fc2f5.csv` | 100 | 100 | 100% | 38.73 ms | 31.09 ms | 15.78 ms | 113.02 ms | 19.36 ms |
| Classic RFCOMM | 3 m | `68e40798` | `rfcomm_3m_68e40798.csv` | 100 | 100 | 100% | 45.42 ms | 36.19 ms | 13.85 ms | 126.53 ms | 22.71 ms |
| Classic RFCOMM | 5 m | `9f28186a` | `rfcomm_5m_9f28186a.csv` | 100 | 100 | 100% | 30.07 ms | 20.73 ms | 11.04 ms | 247.72 ms | 15.04 ms |
| BLE GATT | 1 m | `986de850` | `ble_1m_986de850.csv` | 100 | 100 | 100% | 63.92 ms | 65.63 ms | 42.34 ms | 92.92 ms | 31.96 ms |
| BLE GATT | 3 m | `27565864` | `ble_3m_27565864.csv` | 100 | 100 | 100% | 65.00 ms | 60.72 ms | 38.60 ms | 100.50 ms | 32.50 ms |
| BLE GATT | 5 m | `f199c916` | `ble_5m_f199c916.csv` | 100 | 100 | 100% | 65.49 ms | 61.05 ms | 46.07 ms | 111.43 ms | 32.75 ms |

*(Original exported filenames on host Downloads before packaging: `itantra_test_336fc2f5_1797101671274.csv`, `3.csv`, `itantra_test_9f28186a_1797102054195.csv`, `1m.csv`, `3m.csv`, `5m.csv`.)*

### Aggregate Averages Across 1 m, 3 m, and 5 m
- **RFCOMM Mean Average RTT:** **38.07 ms** (estimated one-way latency `RTT/2` ≈ **19.04 ms**, estimate)
- **BLE Mean Average RTT:** **64.80 ms** (estimated one-way latency `RTT/2` ≈ **32.40 ms**, estimate)
- **Demonstrated Range:** At least 5 metres for both RFCOMM and BLE (maximum range not established).
