# iTantra: offline Indic voice over Bluetooth

Two phones, no internet: speak Hindi or Kannada on one phone,
hear it spoken on the other. Speech is transcribed on-device (AI4Bharat IndicConformer INT8), only the text is
sent over Bluetooth (RFCOMM or BLE), and the receiver speaks it with an offline Piper voice. An SOS button sends
an alarm and a spoken emergency message.

* How to build and run: [docs/RUNNING.md](docs/RUNNING.md)
* How it fits together: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
* Component reports: `prototypes/bluetooth/` (transport), `modules/offline-stt-benchmark/` (speech-to-text)

Quick start

```bash
python scripts/fetch_models.py     # models -> connected phone
./gradlew :app:installDebug        # install, then open the Voice tab
```
