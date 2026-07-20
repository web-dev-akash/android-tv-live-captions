# gRPC Streaming + Silero VAD — Design Spec
_Date: 2026-04-28_

## Goal

Replace the current 10-second batch REST pipeline with a real-time gRPC streaming pipeline backed by NVIDIA Triton (Bhashini NVCF endpoint) and Silero VAD for speech-gated chunk delivery. Target caption latency: ~400ms from speech onset.

---

## Current Architecture (to be replaced)

```
AudioCaptureManager → PCM int16 buffer (10s) → WavEncoder → OkHttp POST (Bhashini REST) → transcript
```

Problems:
- Fixed 10s latency before any transcript appears
- Sends silent audio, wasting bandwidth and degrading ASR accuracy
- Batch HTTP does not use the Triton streaming capability

---

## New Architecture

```
AudioCaptureManager  (unchanged)
    │  PCM int16 chunks, 400ms, 16kHz mono
    ▼
AudioStreamProcessor  (new)
    ├─ int16 → float32 normalised to [-1.0, 1.0]
    ├─ feeds 512-sample (32ms) frames to SileroVadDetector
    ├─ state machine: SILENCE → SPEAKING → SILENCE
    └─ emits: SpeechChunk(float32[]) | UtteranceEnd
    ▼
TritonGrpcClient  (new)
    ├─ ManagedChannel → grpc.nvcf.nvidia.com:443, TLS, OkHttp transport
    ├─ one bidirectional ModelStreamInfer stream per recording session
    ├─ sends AUDIO_CHUNK + SESSION_ID + IS_FINAL per event
    └─ callback: onTranscript(text: String, isFinal: Boolean)
    ▼
CaptionsViewModel  (updated)
    └─ partial transcripts → currentLine (real-time)
       isFinal transcripts → committed to captionLines
```

---

## Components

### SileroVadDetector
- Model: Silero VAD v5 ONNX (~2MB), loaded from `assets/silero_vad.onnx`
- Runtime: `onnxruntime-android:1.18.0`
- Input: `float32[1, 512]` — one 32ms frame at 16kHz
- Output: speech probability `Float` in [0.0, 1.0]
- State: LSTM `h` and `c` tensors carried across frames; reset at session start
- Threshold: `0.5` (speech if prob ≥ 0.5)
- One instance per recording session

### AudioStreamProcessor
- Converts each int16 PCM byte array to float32 array (divide by 32768f)
- Splits 400ms chunk into twelve 32ms frames, runs each through `SileroVadDetector`
- Internal state machine:

```
SILENCE ──(≥3 consecutive speech frames)──► SPEAKING
SPEAKING ──(silence hangover 300ms expires)──► SILENCE, emits UtteranceEnd
```

- **SPEAKING:** emits `SpeechChunk(float32[])` for each 400ms chunk
- **SILENCE:** discards chunk, no gRPC traffic
- **Hangover:** 300ms silence required before utterance ends — prevents false cuts mid-word
- **Safety flush:** if utterance exceeds 30s with no silence, force-emit `UtteranceEnd` to prevent unbounded sessions
- **Minimum utterance:** <200ms (6 frames) discarded as noise

### TritonGrpcClient
- Protocol: Triton KFServing V2, `ModelStreamInfer` bidirectional RPC
- Proto: `grpc_service.proto` from triton-inference-server/common, compiled to Kotlin stubs at build time
- Channel: `ManagedChannelBuilder` → OkHttp transport, TLS enabled, `grpc.nvcf.nvidia.com:443`
- Model name: `asr_streaming`
- Auth headers set on each call: `authorization: Bearer <nvapi-key>`, `function-id: <uuid>`
- Session lifecycle:
  - `startSession(sessionId: String, langId: String)` — opens stream
  - `sendChunk(samples: FloatArray, isFinal: Boolean)` — async infer
  - `stopSession()` — stop stream
- Tensor mapping per chunk:
  - `AUDIO_CHUNK` — `FP32`, shape `[N]` (samples count)
  - `SESSION_ID` — `BYTES`, shape `[1]`
  - `LANG_ID` — `BYTES`, shape `[1]`
  - `IS_FINAL` — `BOOL`, shape `[1]`
  - `HOTWORD_LIST` — `BYTES`, shape `[1]`, value `""`
  - `HOTWORD_WEIGHT` — `FP32`, shape `[1]`, value `20.0`
  - `ALPHA` — `FP32`, shape `[1]`, value `1.0`
  - `BETA` — `FP32`, shape `[1]`, value `0.0`
- Response: `PARTIAL_TRANSCRIPT` (string) + `SESSION_CLOSED` (bool) per chunk
- `onTranscript(text, isFinal=SESSION_CLOSED)` callback to ViewModel

### CaptionsViewModel changes
Removed:
- `timerJob`, `AUTO_SEND_INTERVAL_MS`
- `apiQueue`, `startApiProcessor()`
- `flushAudioBuffer()`, `sendToApi()`

Added:
- `audioStreamProcessor: AudioStreamProcessor`
- `tritonClient: TritonGrpcClient`
- `startRecording()` calls `tritonClient.startSession()` then wires `AudioStreamProcessor` events to `sendChunk()`
- `onTranscript` callback: partial → update `currentLine`; isFinal → append to `captionLines`, clear `currentLine`

`CaptionsUiState` shape is unchanged — same fields consumed by `CaptionsScreen`.

Remote mic path (`startRemoteCapture`) follows identical `AudioStreamProcessor → TritonGrpcClient` pipeline; phone PCM chunks are int16 and processed identically.

---

## Error Handling

| Error | Action |
|---|---|
| `UNAVAILABLE` / `DEADLINE_EXCEEDED` | Retry once after 1s, then set `errorMessage` |
| `UNAUTHENTICATED` | Surface immediately, no retry |
| `RESOURCE_EXHAUSTED` | Surface "server busy", no retry |
| Stream closed mid-utterance (`SESSION_CLOSED` unexpectedly) | Re-open stream, continue |
| Continuous speech > 30s | Force `UtteranceEnd` as safety flush |
| Utterance < 200ms | Discard silently |

---

## Build Changes

### `app/build.gradle.kts` — new dependencies
```kotlin
implementation("io.grpc:grpc-okhttp:1.64.0")
implementation("io.grpc:grpc-protobuf-lite:1.64.0")
implementation("io.grpc:grpc-stub:1.64.0")
implementation("com.google.protobuf:protobuf-javalite:3.25.3")
implementation("com.microsoft.onnxruntime:onnxruntime-android:1.18.0")
```

Protobuf Gradle plugin added to compile `app/src/main/proto/grpc_service.proto` into Kotlin stubs.

### `BuildConfig` field changes (`app/build.gradle.kts`)
Removed: `API_KEY`, `ASR_SERVICE_ID` (REST-only)
Added:
```kotlin
buildConfigField("String", "NVCF_API_KEY", "\"nvapi-...\"")
buildConfigField("String", "NVCF_FUNCTION_ID", "\"9457fa8e-c73a-465a-9a80-b2eb40a34c5f\"")
```

### `app/src/main/assets/silero_vad.onnx`
Downloaded from Silero GitHub releases (v5), committed to repo.

---

## Files Created
| File | Purpose |
|---|---|
| `app/.../grpc/TritonGrpcClient.kt` | gRPC stream lifecycle + tensor serialisation |
| `app/.../audio/SileroVadDetector.kt` | ONNX VAD wrapper |
| `app/.../audio/AudioStreamProcessor.kt` | int16→float32 + VAD state machine |
| `app/src/main/proto/grpc_service.proto` | Triton KFServing V2 proto |
| `app/src/main/assets/silero_vad.onnx` | Silero VAD model |

## Files Deleted
| File | Reason |
|---|---|
| `SttApiClient.kt` | Replaced by TritonGrpcClient |
| `SttApiModels.kt` | No REST response models needed |
| `WavEncoder.kt` | Triton takes raw float32, not WAV |
| `FlacEncoder.kt` | No longer used |

---

## Testing

### Unit tests
- `SileroVadDetector`: zero-array → prob < 0.5; sine wave at 200Hz → prob ≥ 0.5
- `AudioStreamProcessor`: mock VAD, verify SpeechChunk/UtteranceEnd event sequence and hangover timing
- `TritonGrpcClient`: in-process mock gRPC server, verify tensor names/shapes, IS_FINAL logic, retry on UNAVAILABLE

### Device tests
- End-to-end latency: speech onset → caption on screen (target <1s)
- VAD threshold in real environment (TV audio bleed)
- Remote mic path: phone → TCP → gRPC
- TLS handshake on Sony TV Android build
