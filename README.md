# iTantra

Offline Indic voice communication over Bluetooth, for Android.

One person speaks Hindi or Kannada into a phone. The phone converts the speech to text, sends only the text to a nearby phone over Bluetooth, and the second phone speaks it aloud. Speech recognition and speech synthesis both run on the devices, so no internet connection or server is needed. An SOS button sends an alarm and a spoken emergency message.

Built as a VTU 5th-semester mini-project at GSSS Institute of Engineering and Technology for Women, Mysuru, and as an entry for Smart India Hackathon 2026 (problem statement SIH26173).

## How it works

```
Phone A                                          Phone B
mic (16 kHz) -> speech-to-text -> V1|hi|MSG|text ==Bluetooth==> text clean-up -> text-to-speech -> speaker
                 IndicConformer     (30-90 bytes)  RFCOMM / BLE                    Piper / VITS
```

Only text crosses the Bluetooth link. A typical spoken sentence becomes 30 to 90 bytes, compared with tens of kilobytes for audio. The voice layer only needs "send a line" and "receive a line" from the transport, so RFCOMM and BLE are interchangeable.

Message format:

```
V1|<language code>|<MSG or SOS>|<text, at most 400 characters>
```

## Status

The full pipeline (speak on one phone, hear it on the other, SOS) was tested on two phones. Figures below are from our own runs; see the linked reports for method and limits.

| Area | Result | Setup |
|---|---|---|
| Bluetooth delivery | 100 of 100 messages in all 28 runs, 1 to 5 m | Galaxy S23 and Galaxy A50 |
| Round-trip time, 100 B | RFCOMM 38 ms, BLE 65 ms (mean of 1, 3, 5 m) | same |
| Round-trip time, 2 KB | RFCOMM 253 ms, BLE 1030 ms | same |
| Hindi speech-to-text, in app | 333 ms average, RTF 0.154 (8 utterances, about 2 s each) | Redmi 12 5G, sherpa-onnx 1.13.8 |
| Hindi text-to-speech, in app | first audio 182 ms average, RTF 0.147 | Galaxy S23, sherpa-onnx 1.13.8 |
| Speech-to-text benchmark | 600 ms for 11.9 s of Hindi, 632 ms for 12.5 s of Kannada | Galaxy S23 FE, sherpa-onnx 2.0.4 |
| Range in a field test | RFCOMM usable at 35 m or more; BLE about 2 m | Redmi 12 5G and Galaxy S23 |

Caveats worth knowing before relying on these numbers:

- Word accuracy was measured on one clip per language (Hindi synthetic, Kannada human), so it is not a general accuracy figure.
- The BLE range result is from one phone pair where one phone lacked LE Coded PHY and a background app was polling BLE. It is not a limit of BLE in general.
- Kannada speech-to-text has not been timed inside the app yet.

## Languages

| Language | Speech input | Voice output |
|---|---|---|
| Hindi | IndicConformer INT8 | Piper `hi_IN-rohan-medium` |
| Kannada | IndicConformer INT8 | Piper `kn_IN-google-medium` (packaged with a script) |
| English | typed | Piper `en_US-lessac-medium` |
| Marathi, Tamil, Telugu | typed | Piper (packaged with a script) |
| Odia | typed | Meta MMS-TTS (`mms-tts-ory`), exported to ONNX |

If a voice model is not on the phone, the app falls back to Android's built-in text-to-speech, which works offline only when that language's voice is installed. In the two-phone test, Hindi and English used Piper; Kannada, Marathi and Tamil used the Android fallback. Telugu and Odia were benchmarked only.

## Requirements

- Two Android phones, 64-bit ARM, Android 7.0 (API 24) or newer, with Bluetooth. We recommend 6 GB RAM or more: speech recognition peaks near 600 MB and each voice uses 250 to 300 MB. 4 GB devices are untested.
- About 190 MB of storage per speech-recognition language and 60 to 110 MB per voice.
- Android Studio, JDK 17 or newer, Python 3.8 or newer, and `adb` for installing models.

## Setup

1. Clone the repository and open it in Android Studio. The first Gradle sync downloads `sherpa-onnx-1.13.8.aar` into `app/libs/` and checks its SHA-256.
2. Connect a phone with USB debugging enabled and install the models:
   ```bash
   python scripts/fetch_models.py
   ```
   This downloads the Hindi and Kannada recognition models and the Hindi and English voices, then pushes them to `/sdcard/Android/data/com.itantra.transceiver/files/models/`. Use `--only stt`, `--only tts` or `--no-push` to limit it. Repeat for the second phone.
3. Install the app on both phones:
   ```bash
   ./gradlew :app:installDebug
   ```

Other voices:

```bash
python scripts/package_piper_voice.py --help   # Kannada, Marathi, Tamil, Telugu (needs: pip install onnx)
python scripts/export_odia_mms.py --help       # Odia
```

On Android 11 and later, files pushed with `adb` may need `adb shell chmod -R 775 <models folder>` before the app can read them.

## Using the app

1. Open the **Transceiver** tab. On one phone press START RECEIVER. On the other, choose RFCOMM or BLE and connect to it. For RFCOMM, pair the phones in Android settings first.
2. On both phones open the **Voice** tab and select the same language.
3. Hold HOLD TO TALK, speak, and release. The activity log shows recognition time and message size. The other phone speaks the message.
4. SEND SOS plays an alarm tone, vibrates, and speaks an emergency message on the other phone.
5. The **Bluetooth Test Lab** tab sends test messages of 100 B to 2 KB with chunking, CRC32, acknowledgements and retries, and exports results as CSV.

Keep the app in the foreground on both phones.

## Repository layout

```
app/                           Android app (Kotlin, Jetpack Compose)
  .../transceiver/             Bluetooth transport, Test Lab, MainActivity
  .../transceiver/voice/       recording, speech-to-text, text-to-speech, protocol, Voice tab
modules/offline-stt-benchmark/ speech-to-text benchmark app and report
prototypes/bluetooth/          Bluetooth experiments, results and CSV files
scripts/                       model download, voice packaging, Odia export
docs/                          running guide, architecture, test reports
```

## Tests

```bash
./gradlew :app:testDebugUnitTest
```

Covers the Bluetooth framing and chunking, the Test Lab protocol, the voice message format, and text normalisation.

## Limitations

- Foreground use only; there is no background service.
- No translation: the receiver speaks in the sender's language.
- Voice messages are single text lines. The acknowledgement, retry and CRC32 mechanism belongs to the Test Lab and is not yet applied to voice messages.
- Messages are not encrypted and do not carry sender identity or location.
- SOS uses the alarm audio stream, which most phones allow through normal Do Not Disturb. It is not guaranteed on every device or in alarms-only mode.
- The app is pinned to sherpa-onnx 1.13.8. Version 2.0.x ignores the VITS data directory, so Piper voices cannot be phonemised there.

## Documentation

- [docs/RUNNING.md](docs/RUNNING.md): build, models, first-run checklist
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): layers and design choices
- [docs/Bluetooth_Large_Message_Performance_Testing.md](docs/Bluetooth_Large_Message_Performance_Testing.md): Bluetooth results
- [docs/tts-benchmark.md](docs/tts-benchmark.md): text-to-speech benchmark
- [modules/offline-stt-benchmark/README.md](modules/offline-stt-benchmark/README.md): speech-to-text benchmark

## Team

Varsha U N, Preksha A P, Chinmayi S, Jhanvi Rani. Guide: Dr. Asha M, Department of Artificial Intelligence and Data Science, GSSSIETW, Mysuru.

## Third-party components

- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx): on-device inference
- [AI4Bharat IndicConformer](https://github.com/AI4Bharat/IndicConformerASR): Hindi and Kannada speech recognition
- [Piper](https://github.com/rhasspy/piper): text-to-speech voices
- [Meta MMS-TTS](https://huggingface.co/facebook/mms-tts-ory): Odia voice

Each model and voice has its own licence. Check it before using them outside this project.

## Licence

MIT. See [LICENSE](LICENSE). The licence covers this repository's code, not the downloaded models.
