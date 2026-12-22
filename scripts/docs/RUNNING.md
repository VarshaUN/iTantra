# Running the iTantra Voice Bridge

**What it does:** hold a button and speak Hindi or Kannada on phone A. Phone A transcribes it offline
(AI4Bharat IndicConformer INT8), sends only the *text* over Bluetooth (RFCOMM or BLE, using the existing
transport with chunking/ACK/CRC), and phone B speaks it aloud offline (Piper TTS). An SOS button sends an
alarm + spoken emergency message.

Everything below was written against the real sherpa-onnx 1.13.8 API, but **the app has not yet been run on
a phone**. Follow the checklist in section 5 and fix what you find; it is ordered so the riskiest parts fail first.

## 1. One-time setup

1. Android Studio (latest stable), JDK 17+ (the repo already has a Gradle JVM toolchain file).
2. Two Android phones (Android 7+; arm64), USB debugging on, Bluetooth on.
3. Open the repo root in Android Studio. The first Gradle sync downloads `sherpa-onnx-1.13.8.aar`
   (~50 MB, SHA-256 verified) into `app/libs/`. If the download fails, put that file there manually.

## 2. Models (about 130 MB for voices + 190 MB per speech language)

Option A, from your laptop (recommended):

```bash
python scripts/fetch_models.py          # downloads and `adb push`es to the connected phone
python scripts/fetch_models.py --only tts   # just the voices
```

Repeat with the second phone connected (or copy the `models_cache/models` folders by hand).

Option B, in the app: Voice tab > **Download Hindi/Kannada STT** (needs internet once, ~190 MB each).
The Piper voices still come from the script (they are tar.bz2 archives).

Models end up in `/sdcard/Android/data/com.itantra.transceiver/files/models/` (removed on uninstall).

| Language | Speech input (STT) | Voice output (TTS) |
|---|---|---|
| Hindi | IndicConformer INT8 | Piper `hi_IN-rohan-medium` |
| Kannada | IndicConformer INT8 | Android system voice, unless a packaged Piper voice is added (below) |
| English | n/a (type instead) | Piper `en_US-lessac-medium` |

If a Piper voice is missing the app automatically falls back to Android's built-in text-to-speech, which
works offline only if that language's voice is installed (Settings > System > Language > Text-to-speech).

**Kannada Piper voice:** the TTS benchmark found an official voice (`kn_IN-google-medium`) that needs manual
packaging for sherpa-onnx (tokens file + metadata). Ask the TTS teammate to package it; put the result in
`models/tts/vits-piper-kn_IN-google-medium/` with the same layout as the Hindi folder
(`*.onnx`, `tokens.txt`, `espeak-ng-data/`) and the app will use it automatically.

## 3. Build and install

```bash
./gradlew :app:testDebugUnitTest      # logic tests (protocol, text normalisation)
./gradlew :app:installDebug           # on each phone
```

## 4. Demo flow

1. Open the app on both phones. **Transceiver** tab: on phone B press START RECEIVER; on phone A pick
   phone B (pair it in Android settings first for RFCOMM) and connect.
2. Both phones: **Voice** tab, pick the same language chip.
3. Phone A: hold HOLD TO TALK, say a short sentence, release. Watch the Activity log: STT time, bytes sent.
4. Phone B speaks it. The log shows time to first audio.
5. Phone A: SEND SOS. Phone B vibrates, plays an alarm tone, then speaks the emergency message.

Keep the app in the foreground on both phones (there is no background service yet).

## 5. First-run checklist (do in this order)

1. App launches, Voice tab shows model status lines. (Fails here? Check `adb logcat | grep -i sherpa`.)
2. Typed message: phone A types "hello" with English selected, phone B speaks it. Proves transport + TTS.
3. Hindi typed message. Proves Piper Hindi.
4. Push-to-talk Hindi. Proves mic + STT (first use loads the model; expect a few seconds once).
5. Kannada speech, then SOS.
6. Switch RFCOMM to BLE and repeat 2 and 4.
7. Try both phones talking, then screen off during a message (does it still arrive?).

## 6. Known limitations (be upfront about these in the report)

* **Untested on hardware** at the time of writing; expect small fixes.
* **sherpa-onnx is pinned to 1.13.8.** Version 2.0.x (used by the STT benchmark module) ignores the Piper
  data dir, so Piper voices cannot phonemize there. The STT code is identical on both versions, but the
  IndicConformer INT8 models were benchmarked on 2.0.4: re-check STT accuracy/speed on 1.13.8 once.
* **Memory:** STT peaks near 600 MB, each Piper voice 250-300 MB. A 4 GB phone may need the "Free memory" button.
* **STT accuracy:** the benchmark measured one clip per language (Hindi used synthetic audio). Do not quote
  91.67% / 86.67% as a general accuracy figure; run the larger test first.
* **No translation:** the receiver speaks in the sender's language. (No offline machine translation yet.)
* **SOS alarm:** uses the alarm audio stream, which most phones allow through normal Do-Not-Disturb;
  it is not a guaranteed override on every device, and "silent / alarms-only" modes can still block it.
* **Not built yet** (from the original proposal): VAD hands-free mode, wake-word, FEC/Protobuf packet format,
  languages beyond Hindi/Kannada/English. The Bluetooth layer's own ACK/retry/CRC is in place.
* **INTERNET permission** exists only for the optional in-app model download; remove it to be strictly offline.
