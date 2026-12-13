# iTantra Bluetooth Prototype Package (`prototypes/bluetooth/`)

This directory packages the **iTantra** Bluetooth Classic RFCOMM + BLE GATT prototype documentation, working Android source files, unit tests, helper scripts, and the six recorded performance CSV datasets.

> **Project Dependency Note:**  
> This prototype is part of the main **iTantra** Android project located at the repository root (`build.gradle.kts`, `app/build.gradle.kts`, `settings.gradle.kts`, `gradle/`). The Kotlin sources in `src/` and unit tests in `tests/` mirror the active files under `app/src/` and rely on the root Gradle project and Android SDK dependencies to build and execute tests.

---

## Directory Structure

- `docs/`
  - `Bluetooth_Prototype_Performance_Report.md` — Full technical report covering architecture, setup, permissions, methodology, RFCOMM vs BLE results, reliability, range, and limitations.
- `src/` — Actual working source files copied from `app/src/main/`:
  - `AndroidManifest.xml`
  - `BluetoothTransport.kt`
  - `BluetoothManager.kt`
  - `BleManager.kt`
  - `TestProtocol.kt`
  - `TestLabController.kt`
  - `TestLabScreen.kt`
  - `MainActivity.kt`
- `tests/` — Actual JVM unit tests copied from `app/src/test/java/com/itantra/transceiver/`:
  - `BleFramingUnitTest.kt`
  - `TestLabUnitTest.kt`
- `scripts/` — Windows batch scripts invoking the repository-root Gradle wrapper (`..\..\..`):
  - `build.bat` — Runs `gradlew.bat :app:assembleDebug` to build the debug APK.
  - `test.bat` — Runs `gradlew.bat :app:testDebugUnitTest` to execute the unit test suite.
- `results/` — Original exported CSV datasets and combined comparison summary:
  - `experiment_summary.md`
  - `rfcomm_1m_336fc2f5.csv` (`1 m`, RFCOMM)
  - `rfcomm_3m_68e40798.csv` (`3 m`, RFCOMM)
  - `rfcomm_5m_9f28186a.csv` (`5 m`, RFCOMM)
  - `ble_1m_986de850.csv` (`1 m`, BLE)
  - `ble_3m_27565864.csv` (`3 m`, BLE)
  - `ble_5m_f199c916.csv` (`5 m`, BLE)

---

## Running the Scripts

From the `prototypes\bluetooth\scripts\` folder (or anywhere on Windows):

```bat
build.bat
test.bat
```

Ensure `ANDROID_HOME` (or `local.properties` at the repository root) points to your installed Android SDK before running the scripts.

## Using the Prototype on Two Android Phones

1. Build and install `app\build\outputs\apk\debug\app-debug.apk` on two physical Android phones.
2. Grant Bluetooth permissions (and Location permission + enable Location toggle on Android 11 and below for BLE scanning).
3. In the **Transceiver** tab, choose **Classic RFCOMM** or **BLE**, start the server/receiver on one phone, and connect from the other phone.
4. Switch to the **Bluetooth Test Lab** tab to run 100-byte ACK/RTT tests and export CSV logs.
