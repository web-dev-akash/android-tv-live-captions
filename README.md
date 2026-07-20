# 📺 Android TV Live Captions

Real-time on-screen speech-to-text captions for **Android TV / Google TV**. The app listens to audio, detects when someone is actually speaking (on-device VAD), streams that speech to a cloud ASR backend over gRPC, and paints live captions on the TV — with sub-second latency. Supports **English + 12 Indian languages** via the **Bhashini** streaming ASR service.

> Works on any Android TV / Google TV device (2017+). Not tied to a specific brand.

---

## ✨ Features

| Feature | Details |
|---|---|
| Real-time captions | ~400ms from speech onset to on-screen text (streaming, not batch) |
| On-device VAD | Silero VAD (ONNX) gates the stream — only speech is sent, silence is dropped |
| Multi-language | English + 12 Indian languages, switchable on-screen |
| 3 audio inputs | Built-in TV mic, USB mic, or **phone-as-mic over Wi-Fi** |
| D-pad navigation | Fully operable with a TV remote; on-screen language/mic dropdowns |
| Caption history | Auto-scrolling history with live "current line" partial transcripts |
| Font size control | Adjustable 16–72sp from the remote |
| Error recovery | Auto-retry with backoff on transient gRPC failures |

---

## 🧩 Repository layout

This is a multi-module project:

| Module | What it is |
|---|---|
| **`app/`** | The Android TV app — audio capture, VAD, gRPC streaming, Compose-for-TV UI. |
| **`mic-companion/`** | Android **phone** app (`com.sonytv.captions.mic`) that streams your phone's mic to the TV over TCP. Useful because many TVs have unreliable built-in/Bluetooth mics. |
| **`server/`** | Optional local **FastAPI + faster-whisper** server for offline testing without the cloud backend. |
| **`docs/`** | Design specs and implementation plans tracking the project's evolution. |

---

## 🏗️ How it works

### Audio → caption pipeline (TV app)

```
Audio source (built-in mic / USB mic / phone over TCP)
     │  PCM 16kHz mono 16-bit, 400ms chunks
     ▼
AudioStreamProcessor
   • int16 → float32 normalize
   • splits chunk into 32ms frames → Silero VAD
   • speech state machine: SILENCE ⇄ SPEAKING (300ms silence hangover)
   • emits SpeechChunk (during speech) / UtteranceEnd (on pause)
     ▼
TritonGrpcClient
   • bidirectional gRPC stream → NVIDIA Triton (Bhashini NVCF), TLS
   • sends audio + session/lang/is-final tensors per chunk
   • receives partial + final transcripts
     ▼
CaptionsViewModel  (MVVM + StateFlow)
   • partial transcript → live "current line"
   • final transcript  → committed to caption history
     ▼
CaptionsScreen  (Jetpack Compose for TV)
```

**Pattern:** MVVM, unidirectional data flow. **Concurrency:** Kotlin Coroutines + Channels.

### Phone-mic path

The phone app (`mic-companion`) records PCM and streams raw bytes over **TCP port 9876** to the TV's `RemoteMicServer`, which reassembles 400ms chunks and feeds the *same* VAD → gRPC pipeline as the local mic. No downstream changes.

```
[Phone] AudioRecord → TCP :9876 → [TV] RemoteMicServer → AudioStreamProcessor → …
```

### Key source files (`app/`)

| File | Responsibility |
|---|---|
| `audio/AudioStreamProcessor.kt` | int16→float32 conversion + VAD speech state machine |
| `audio/SileroVadDetector.kt` | ONNX Runtime wrapper around Silero VAD |
| `audio/AudioCaptureManager.kt` | Mic detection + `AudioRecord` capture |
| `audio/RemoteMicServer.kt` | TCP server for the phone-mic input |
| `grpc/TritonGrpcClient.kt` | gRPC stream lifecycle + Triton tensor serialization |
| `viewmodel/CaptionsViewModel.kt` | Orchestration + UI state |
| `ui/screens/CaptionsScreen.kt` | Main caption UI (Compose for TV) |

---

## 🛠️ Tech stack

Kotlin 2.0 · JDK 17 · Jetpack Compose for TV · Android `AudioRecord` · Silero VAD via ONNX Runtime · gRPC (grpc-okhttp, protobuf-lite) · NVIDIA Triton / Bhashini streaming ASR · Gradle (Kotlin DSL). Local test server: Python · FastAPI · faster-whisper. **Min SDK 26 · Target SDK 35.**

---

## ⚙️ Setup

### 1. Credentials

Secrets are read from `local.properties` (gitignored) — never committed. Copy the template and fill in your values:

```bash
cp local.properties.example local.properties
```

Then set:

```properties
sdk.dir=/path/to/your/Android/sdk
NVCF_API_KEY=nvapi-...              # Bhashini / NVIDIA NVCF key
NVCF_FUNCTION_ID=xxxxxxxx-xxxx-...  # NVCF function id
```

`app/build.gradle.kts` reads these into `BuildConfig` at build time.

### 2. Build

```bash
./gradlew assembleDebug          # TV app
./gradlew :mic-companion:assembleDebug   # phone app
# APKs under app/build/outputs/apk/ and mic-companion/build/outputs/apk/
```

### 3. Deploy to a TV via ADB

Enable Developer Options on the TV (Settings → About → click Build 7×), turn on USB/Network debugging, then:

```bash
adb connect <TV_IP>:5555            # or connect via USB
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.sonytv.captions/.MainActivity
adb shell pm grant com.sonytv.captions android.permission.RECORD_AUDIO
```

> The app's package id is `com.sonytv.captions` (historical) — used above for ADB.

### 4. (Optional) Run the local test server

```bash
cd server
pip install -r requirements.txt
uvicorn server:app --host 0.0.0.0 --port 8000
```

---

## 🌐 Supported languages

Hindi (default), English, Bengali, Gujarati, Kannada, Malayalam, Marathi, Odia, Punjabi, Tamil, Telugu, Urdu.

---

## 🔧 Troubleshooting

| Symptom | Check |
|---|---|
| No captions appear | `adb logcat -s TritonGrpcClient` for gRPC status/auth errors; verify `NVCF_API_KEY` |
| Mic won't initialize | Some TVs disable the built-in mic — use a USB mic or the phone companion |
| Phone mic can't connect | Phone and TV on same Wi-Fi; TV firewall allows port 9876 |
| High latency | Prefer wired/strong Wi-Fi; check `AudioStreamProcessor` chunk timing |

Useful logs:

```bash
adb logcat -s CaptionsViewModel TritonGrpcClient AudioStreamProcessor SileroVadDetector RemoteMicServer
```

---

## 🙏 Credits

- [Bhashini / ULCA](https://bhashini.gov.in/) — streaming ASR
- [Silero VAD](https://github.com/snakers4/silero-vad) — voice activity detection
- [Jetpack Compose for TV](https://developer.android.com/jetpack/compose/tv) — UI toolkit
