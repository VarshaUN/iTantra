# iTantra Bluetooth Prototype Package (`prototypes/bluetooth/`)

This directory contains the complete **SIH'26 Bluetooth prototype** deliverables for **iTantra** (`com.itantra.transceiver`), covering Bluetooth Classic RFCOMM and BLE GATT two-way messaging, application-level chunking with CRC32 validation, RTT/reliability benchmarking, observational battery sampling, unit tests, build/test scripts, and all 28 recorded CSV datasets.

> **Project Dependency Note:**  
> The Kotlin sources in `src/` and unit tests in `tests/` mirror the active files under `app/src/` in this repository and rely on the root Android Gradle project (`build.gradle.kts`, `app/build.gradle.kts`, `settings.gradle.kts`, `gradle/`) to compile and run unit tests.

---

## Directory Structure

- `docs/`
  - `Bluetooth_Prototype_Performance_Report.md` — Final SIH'26 technical report covering setup, architecture, methodology, 100 B / 500 B / 1 KB / 2 KB RFCOMM vs BLE results at 1 m / 3 m / 5 m, reliability, range, battery observations, and issues/resolutions.
  - `Bluetooth_Large_Message_Performance_Testing.md` — Chunking, range, battery procedure, and CSV schema guide.
- `src/` — Actual working Android/Kotlin sources copied verbatim from `app/src/main/`:
  - `AndroidManifest.xml`
  - `BatteryMonitor.kt`
  - `BleManager.kt`
  - `BluetoothManager.kt`
  - `BluetoothTransport.kt`
  - `MainActivity.kt`
  - `TestLabController.kt`
  - `TestLabScreen.kt`
  - `TestProtocol.kt`
- `tests/` — Actual JVM unit tests copied verbatim from `app/src/test/java/com/itantra/transceiver/`:
  - `BleFramingUnitTest.kt`
  - `ChunkProtocolUnitTest.kt`
  - `TestLabUnitTest.kt`
- `scripts/` — Relative-path Windows batch scripts invoking the repository-root Gradle wrapper (`..\..\..`):
  - `build.bat` — Runs `gradlew.bat :app:assembleDebug`
  - `test.bat` — Runs `gradlew.bat :app:testDebugUnitTest`
- `results/` — All 28 raw exported CSV files (`100 B`, `500 B`, `1024 B`, `2048 B` at `1 m`, `3 m`, `5 m`) plus `experiment_summary.md`.

---

## Running Build & Unit Tests

From `prototypes\bluetooth\scripts\` (or repository root):

```bat
build.bat
test.bat
```

Or run the full clean verification from the repository root:

```bat
gradlew.bat clean :app:assembleDebug :app:testDebugUnitTest --console=plain
```

Ensure `ANDROID_HOME` (or `local.properties` at the repository root) points to your Android SDK.
