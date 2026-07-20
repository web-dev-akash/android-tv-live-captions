# Phone Mic Remote Input — Design Spec
**Date:** 2026-04-27  
**Status:** Approved

## Background

The Sony Android TV (API 30) has a physically inactive built-in mic and a Bluetooth stack that rejects all SCO/BLE mic input. A phone-as-mic solution is required as a permanent input option alongside USB and built-in mic.

---

## Architecture

```
[Phone App]                          [Sony TV App]
AudioRecord (16kHz mono 16bit PCM)
      ↓
  TCP Socket ──────────────────────→ RemoteMicServer (ServerSocket :9876)
  (raw PCM bytes)                          ↓
                                    onChunkReady callback
                                    CaptionsViewModel.audioBuffer
                                          ↓
                                    Bhashini STT API
```

Both apps share the same audio parameters:
- Sample rate: 16,000 Hz
- Channel: Mono
- Encoding: PCM 16-bit
- Chunk size: 12,800 bytes (400ms of audio)

---

## TV Side Changes

### New: `RemoteMicServer.kt`
- Opens `ServerSocket` on port **9876**
- Accepts one client connection at a time
- Reads raw PCM bytes from socket, accumulates into 400ms chunks
- Emits chunks via `onChunkReady: (ByteArray) -> Unit` — same interface as `AudioCaptureManager`
- Exposes local WiFi IP via `getLocalIpAddress(): String?`
- On phone disconnect: emits nothing, transitions state to Idle

### Modified: `CaptionsViewModel.kt`
- Add `startRemoteCapture()` / `stopRemoteCapture()` alongside existing `startRecording()` / `stopRecording()`
- `RemoteMicServer` feeds the same `audioBuffer` — no downstream changes
- New UI state field: `remoteMicIp: String?` (TV's IP, shown when remote mode is active)
- New UI state field: `phoneConnected: Boolean`

### Modified: `CaptionsScreen.kt`
- Add "Remote Mic (Phone)" as a selectable input source in the device list
- When selected and server is waiting: show `"Connect phone to: <ip>:9876"`
- When phone connects: show "Phone mic connected"

---

## Phone Companion App (`mic-companion` module)

**Application ID:** `com.sonytv.captions.mic`  
**Min SDK:** 26

### `MainActivity`
- Text field: TV IP address (persisted in SharedPreferences)
- Start / Stop button
- Status label: Idle → Connecting → Streaming → Disconnected/Error
- Requests `RECORD_AUDIO` permission on first launch

### `MicStreamClient.kt`
- Connects TCP socket to `tvIp:9876` with 5s timeout
- Starts `AudioRecord` (16kHz, mono, PCM 16bit)
- Streams raw PCM bytes to socket output stream in a coroutine loop
- On stop: closes socket and `AudioRecord` cleanly
- On socket write failure: stops and surfaces error to UI

### Dependencies
- `androidx.core.ktx`
- `kotlinx-coroutines-android`
- No shared module — audio constants duplicated (3 values)

---

## Error Handling

| Scenario | TV behaviour | Phone behaviour |
|---|---|---|
| No phone connects | Show "Waiting for phone…" indefinitely | — |
| Phone disconnects mid-session | Idle state, "Phone disconnected" message | Stops recording |
| Port 9876 already in use | "Could not start mic server" error | — |
| Wrong TV IP / unreachable | — | "Could not reach TV at `<ip>`" + retry |
| Permission denied | — | Permission rationale → Settings |
| TV disconnects | — | "TV disconnected", stop recording |

---

## What Is NOT Changed
- `CaptionsViewModel` transcription pipeline
- `SttApiClient`
- `WavEncoder`
- `AudioCaptureManager` (existing local mic path unchanged)
- Settings screen
