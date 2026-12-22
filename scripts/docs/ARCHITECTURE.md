# Architecture

```mermaid
flowchart LR
  subgraph A[Phone A - speaker]
    MIC[Microphone 16 kHz] --> REC[AudioRecorder]
    REC --> STT[SttEngine<br/>IndicConformer INT8<br/>sherpa-onnx]
    STT --> PROTO_A["VoiceProtocol.encode<br/>V1 | lang | MSG | text"]
  end
  PROTO_A -->|"text only (~100-300 B)<br/>RFCOMM or BLE<br/>chunk + ACK + retry + CRC32"| PROTO_B
  subgraph B[Phone B - listener]
    PROTO_B["VoiceProtocol.decode"] --> NORM[TextNormalizer<br/>digits + sentence split]
    NORM --> TTS[TtsManager<br/>Piper VITS via sherpa-onnx<br/>fallback: Android TTS]
    TTS --> PLAY[AudioPlayer<br/>AudioTrack]
    PROTO_B -. SOS .-> ALERT[Alarm tone + vibration]
  end
```

| Layer | Code | Origin |
|---|---|---|
| Bluetooth transport (RFCOMM + BLE, chunking, ACK, CRC32) | `app/.../transceiver/Bluetooth*.kt`, `BleManager.kt`, `TestProtocol.kt` | Bluetooth teammate |
| STT benchmark + model selection | `modules/offline-stt-benchmark` | STT teammate |
| TTS benchmark | Piper/VITS report | TTS teammate |
| Voice Bridge (this layer) | `app/.../transceiver/voice/` | integration |

Design choices

* **Only text crosses Bluetooth.** A Hindi sentence is about 120 bytes on the wire, versus tens of KB for audio.
* **The voice layer is transport-agnostic.** It only needs `sendMessage(String)` and `onMessageReceived(String)`
  from the existing `BluetoothTransport` interface, so RFCOMM and BLE both work unchanged.
* **Models are side-loaded** (adb or one-time download) and live in the app's external files directory.
* **Piper first, Android TTS second**, so the demo still speaks if a voice is missing.
* **Sentence chunking:** the first sentence starts playing while later ones are still being synthesized.
