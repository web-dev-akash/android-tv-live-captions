# Phone Mic Remote Input Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add phone-as-microphone as a permanent input option in the Sony TV captions app, streaming raw PCM audio over TCP from an Android phone companion app.

**Architecture:** Phone runs `MicStreamClient` which connects to `RemoteMicServer` (TCP :9876) on the TV and streams raw PCM bytes. TV accumulates bytes into 400ms chunks and feeds them into the existing `audioBuffer` → `apiQueue` → Bhashini STT pipeline unchanged.

**Tech Stack:** Kotlin, Coroutines, Java `ServerSocket`/`Socket`, Jetpack Compose, Android `AudioRecord`

---

## File Map

**TV app — new/modified:**
- CREATE: `app/src/main/java/com/sonytv/captions/audio/RemoteMicServer.kt`
- MODIFY: `app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt`
- MODIFY: `app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt`

**Phone companion — new module:**
- MODIFY: `settings.gradle.kts`
- CREATE: `mic-companion/build.gradle.kts`
- CREATE: `mic-companion/proguard-rules.pro`
- CREATE: `mic-companion/src/main/AndroidManifest.xml`
- CREATE: `mic-companion/src/main/res/values/themes.xml`
- CREATE: `mic-companion/src/main/java/com/sonytv/captions/mic/MicStreamClient.kt`
- CREATE: `mic-companion/src/main/java/com/sonytv/captions/mic/MainActivity.kt`

---

## Task 1: Create `RemoteMicServer.kt`

**Files:**
- Create: `app/src/main/java/com/sonytv/captions/audio/RemoteMicServer.kt`

- [ ] **Step 1: Create the file**

```kotlin
package com.sonytv.captions.audio

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections

private const val TAG = "RemoteMicServer"
const val REMOTE_MIC_PORT = 9876
const val REMOTE_MIC_DEVICE_TYPE = 999   // sentinel — not a real AudioDeviceInfo type
const val REMOTE_MIC_DEVICE_ID   = -1

class RemoteMicServer {

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    fun getLocalIpAddress(): String? = try {
        Collections.list(NetworkInterface.getNetworkInterfaces())
            .flatMap { Collections.list(it.inetAddresses) }
            .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
            ?.hostAddress
    } catch (e: Exception) {
        Log.w(TAG, "Could not get IP: ${e.message}")
        null
    }

    fun start(
        scope: CoroutineScope,
        onPhoneConnected: () -> Unit,
        onPhoneDisconnected: () -> Unit,
        onChunkReady: (ByteArray) -> Unit
    ) {
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket(REMOTE_MIC_PORT)
                serverSocket = ss
                Log.d(TAG, "Listening on :$REMOTE_MIC_PORT")
                while (isActive) {
                    val client = ss.accept()
                    Log.d(TAG, "Phone connected: ${client.inetAddress}")
                    onPhoneConnected()
                    handleClient(client, onChunkReady)
                    Log.d(TAG, "Phone disconnected")
                    onPhoneDisconnected()
                }
            } catch (e: Exception) {
                if (isActive) Log.e(TAG, "Server error: ${e.message}")
            }
        }
    }

    private fun handleClient(socket: Socket, onChunkReady: (ByteArray) -> Unit) {
        try {
            val input = socket.getInputStream()
            val buffer = ByteArray(AudioCaptureManager.CHUNK_BYTES)
            var accumulated = ByteArray(0)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                accumulated += buffer.copyOf(read)
                while (accumulated.size >= AudioCaptureManager.CHUNK_BYTES) {
                    onChunkReady(accumulated.copyOf(AudioCaptureManager.CHUNK_BYTES))
                    accumulated = accumulated.copyOfRange(
                        AudioCaptureManager.CHUNK_BYTES, accumulated.size
                    )
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Client read ended: ${e.message}")
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    fun stop() {
        serverJob?.cancel()
        serverJob = null
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        Log.d(TAG, "Server stopped")
    }
}
```

- [ ] **Step 2: Verify it compiles**

```bash
cd /Users/akash/Downloads/SonyTVCaptions
./gradlew :app:compileDebugKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/audio/RemoteMicServer.kt
git commit -m "feat: add RemoteMicServer TCP audio receiver on port 9876"
```

---

## Task 2: Update `CaptionsViewModel` for remote mic

**Files:**
- Modify: `app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt`

- [ ] **Step 1: Add new UI state fields to `CaptionsUiState`**

Find the `data class CaptionsUiState(` block and add two fields at the end:

```kotlin
data class CaptionsUiState(
    val isRecording: Boolean = false,
    val captionLines: List<String> = emptyList(),
    val currentLine: String = "",
    val statusMessage: String = "Press ▶ to start",
    val fontSize: Float = 32f,
    val autoScroll: Boolean = true,
    val selectedLanguage: SupportedLanguage = SupportedLanguage.HINDI,
    val availableDevices: List<AudioInputDevice> = emptyList(),
    val selectedDevice: AudioInputDevice? = null,
    val latencyMs: Long = 0L,
    val connectionOk: Boolean = true,
    val errorMessage: String? = null,
    val remoteMicIp: String? = null,       // TV's IP shown when remote mic is active
    val phoneConnected: Boolean = false    // true while phone is streaming
)
```

- [ ] **Step 2: Add `RemoteMicServer` instance and remote mic device constant inside `CaptionsViewModel`**

Add after `private val apiClient = SttApiClient()`:

```kotlin
private val remoteMicServer = RemoteMicServer()

private val remoteMicDevice = AudioInputDevice(
    id   = REMOTE_MIC_DEVICE_ID,
    name = "Remote Mic (Phone)",
    type = REMOTE_MIC_DEVICE_TYPE
)
```

- [ ] **Step 3: Update `refreshDevices()` to append the remote mic device**

Replace the existing `refreshDevices()`:

```kotlin
fun refreshDevices() {
    audioManager.refreshDevices()
    _uiState.update {
        it.copy(
            availableDevices = audioManager.availableDevices.value + remoteMicDevice,
            selectedDevice   = audioManager.selectedDevice.value
        )
    }
}
```

- [ ] **Step 4: Update `toggleRecording()` to route based on selected device**

Replace the existing `toggleRecording()`:

```kotlin
fun toggleRecording() {
    val isRemote = _uiState.value.selectedDevice?.type == REMOTE_MIC_DEVICE_TYPE
    if (_uiState.value.isRecording) {
        if (isRemote) stopRemoteCapture() else stopRecording()
    } else {
        if (isRemote) startRemoteCapture() else startRecording()
    }
}
```

- [ ] **Step 5: Add `startRemoteCapture()` after `startRecording()`**

```kotlin
fun startRemoteCapture() {
    if (_uiState.value.isRecording) return
    Log.d(TAG, "startRemoteCapture()")
    chunkIndex = 0
    val ip = remoteMicServer.getLocalIpAddress()

    _uiState.update {
        it.copy(
            isRecording   = true,
            remoteMicIp   = ip,
            phoneConnected = false,
            statusMessage = "Connect phone to: $ip:$REMOTE_MIC_PORT",
            errorMessage  = null
        )
    }

    viewModelScope.launch(Dispatchers.Default) {
        bufferMutex.withLock { audioBuffer.reset() }
    }

    timerJob = viewModelScope.launch {
        while (isActive) {
            delay(AUTO_SEND_INTERVAL_MS)
            flushAudioBuffer()
        }
    }

    remoteMicServer.start(
        scope = viewModelScope,
        onPhoneConnected = {
            _uiState.update { it.copy(phoneConnected = true, statusMessage = "Recording…") }
        },
        onPhoneDisconnected = {
            _uiState.update {
                it.copy(
                    phoneConnected = false,
                    statusMessage  = "Phone disconnected — reconnect to resume"
                )
            }
        },
        onChunkReady = { pcmChunk ->
            viewModelScope.launch(Dispatchers.Default) {
                bufferMutex.withLock { audioBuffer.write(pcmChunk) }
            }
        }
    )
}
```

- [ ] **Step 6: Add `stopRemoteCapture()` after `stopRecording()`**

```kotlin
fun stopRemoteCapture() {
    if (!_uiState.value.isRecording) return
    Log.d(TAG, "stopRemoteCapture()")
    timerJob?.cancel()
    timerJob = null
    remoteMicServer.stop()

    viewModelScope.launch(Dispatchers.Default) {
        flushAudioBuffer()
    }

    _uiState.update {
        it.copy(
            isRecording    = false,
            phoneConnected = false,
            remoteMicIp    = null,
            statusMessage  = "Stopped"
        )
    }
}
```

- [ ] **Step 7: Update `onCleared()` to stop remote server**

Replace existing `onCleared()`:

```kotlin
override fun onCleared() {
    super.onCleared()
    audioManager.stopCapture()
    remoteMicServer.stop()
    apiQueue.close()
}
```

- [ ] **Step 8: Add missing import at top of file**

Add after existing imports:

```kotlin
import com.sonytv.captions.audio.REMOTE_MIC_DEVICE_ID
import com.sonytv.captions.audio.REMOTE_MIC_DEVICE_TYPE
import com.sonytv.captions.audio.REMOTE_MIC_PORT
```

- [ ] **Step 9: Verify it compiles**

```bash
./gradlew :app:compileDebugKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 10: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt
git commit -m "feat: add remote mic mode to CaptionsViewModel"
```

---

## Task 3: Update `CaptionsScreen` to show phone connection info

**Files:**
- Modify: `app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt`

- [ ] **Step 1: Add phone connection info banner below the error banner**

In `CaptionsScreen.kt`, find the `AnimatedVisibility` block for the error banner (around line 109). Add a new `AnimatedVisibility` block immediately after it (before the caption history `Box`):

```kotlin
// Phone mic connection info
AnimatedVisibility(
    visible = uiState.remoteMicIp != null,
    enter   = fadeIn(),
    exit    = fadeOut()
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 40.dp, vertical = 4.dp)
            .background(
                if (uiState.phoneConnected) Color(0xFF1B5E20).copy(alpha = 0.85f)
                else Color(0xFF0D47A1).copy(alpha = 0.85f),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text  = if (uiState.phoneConnected)
                        "Phone mic connected"
                    else
                        "Open TV Mic app on phone → ${uiState.remoteMicIp}:$REMOTE_MIC_PORT",
            color = Color.White,
            fontSize = 18.sp
        )
    }
}
```

- [ ] **Step 2: Add missing import**

Add to the imports at the top of `CaptionsScreen.kt`:

```kotlin
import com.sonytv.captions.audio.REMOTE_MIC_PORT
```

- [ ] **Step 3: Build and verify**

```bash
./gradlew :app:assembleDebug 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/ui/screens/CaptionsScreen.kt
git commit -m "feat: show phone mic connection info on CaptionsScreen"
```

---

## Task 4: Scaffold `mic-companion` module

**Files:**
- Modify: `settings.gradle.kts`
- Create: `mic-companion/build.gradle.kts`
- Create: `mic-companion/proguard-rules.pro`
- Create: `mic-companion/src/main/AndroidManifest.xml`
- Create: `mic-companion/src/main/res/values/themes.xml`

- [ ] **Step 1: Register module in `settings.gradle.kts`**

Replace:
```kotlin
include(":app")
```
With:
```kotlin
include(":app")
include(":mic-companion")
```

- [ ] **Step 2: Create `mic-companion/build.gradle.kts`**

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace   = "com.sonytv.captions.mic"
    compileSdk  = 35

    defaultConfig {
        applicationId = "com.sonytv.captions.mic"
        minSdk        = 26
        targetSdk     = 35
        versionCode   = 1
        versionName   = "1.0.0"
    }

    buildTypes {
        debug   { isDebuggable = true }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
}
```

- [ ] **Step 3: Create `mic-companion/proguard-rules.pro`**

```
# No additional rules needed
```

- [ ] **Step 4: Create `mic-companion/src/main/AndroidManifest.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    <uses-permission android:name="android.permission.INTERNET" />

    <application
        android:label="TV Mic"
        android:allowBackup="false"
        android:theme="@style/Theme.TvMic">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:screenOrientation="portrait">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

    </application>
</manifest>
```

- [ ] **Step 5: Create `mic-companion/src/main/res/values/themes.xml`**

```xml
<resources>
    <style name="Theme.TvMic" parent="android:Theme.Material.Light.NoActionBar" />
</resources>
```

- [ ] **Step 6: Verify module syncs**

```bash
./gradlew :mic-companion:tasks 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 7: Commit**

```bash
git add settings.gradle.kts mic-companion/
git commit -m "feat: scaffold mic-companion Android module"
```

---

## Task 5: Create `MicStreamClient.kt`

**Files:**
- Create: `mic-companion/src/main/java/com/sonytv/captions/mic/MicStreamClient.kt`

- [ ] **Step 1: Create the file**

```kotlin
package com.sonytv.captions.mic

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.InetSocketAddress
import java.net.Socket

private const val TAG          = "MicStreamClient"
private const val SAMPLE_RATE  = 16000
private const val CHUNK_BYTES  = 12800   // 400ms at 16kHz mono 16bit — must match TV app

class MicStreamClient(private val context: Context) {

    private var job: Job? = null

    fun start(
        scope: CoroutineScope,
        tvIp: String,
        port: Int = 9876,
        onStatus: (String) -> Unit
    ) {
        if (!hasPermission()) {
            onStatus("Error: microphone permission not granted")
            return
        }
        job = scope.launch(Dispatchers.IO) {
            try {
                onStatus("Connecting…")
                val socket = Socket()
                socket.connect(InetSocketAddress(tvIp.trim(), port), 5000)
                Log.d(TAG, "Connected to $tvIp:$port")
                onStatus("Streaming")

                val output = socket.getOutputStream()
                val bufferSize = maxOf(
                    AudioRecord.getMinBufferSize(
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT
                    ) * 2,
                    CHUNK_BYTES
                )

                @Suppress("MissingPermission")
                val record = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )

                record.startRecording()
                Log.d(TAG, "AudioRecord started")
                val buffer = ByteArray(CHUNK_BYTES)

                try {
                    while (isActive && !socket.isClosed) {
                        val read = record.read(buffer, 0, buffer.size)
                        if (read > 0) output.write(buffer, 0, read)
                    }
                } finally {
                    record.stop()
                    record.release()
                    try { socket.close() } catch (_: Exception) {}
                    onStatus("Disconnected")
                    Log.d(TAG, "Stopped")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error: ${e.message}")
                onStatus("Error: ${e.message ?: "Could not reach TV"}")
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
}
```

- [ ] **Step 2: Verify it compiles**

```bash
./gradlew :mic-companion:compileDebugKotlin 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 3: Commit**

```bash
git add mic-companion/src/main/java/com/sonytv/captions/mic/MicStreamClient.kt
git commit -m "feat: add MicStreamClient TCP audio sender for companion app"
```

---

## Task 6: Create companion `MainActivity.kt`

**Files:**
- Create: `mic-companion/src/main/java/com/sonytv/captions/mic/MainActivity.kt`

- [ ] **Step 1: Create the file**

```kotlin
package com.sonytv.captions.mic

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope

class MainActivity : ComponentActivity() {

    private val client by lazy { MicStreamClient(this) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* UI reacts to permission state reactively */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        setContent {
            MaterialTheme {
                MicScreen(client = client, scope = lifecycleScope)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        client.stop()
    }
}

@Composable
fun MicScreen(
    client: MicStreamClient,
    scope: kotlinx.coroutines.CoroutineScope
) {
    val context = LocalContext.current
    val prefs   = remember { context.getSharedPreferences("mic_prefs", Context.MODE_PRIVATE) }

    var tvIp       by remember { mutableStateOf(prefs.getString("tv_ip", "") ?: "") }
    var status     by remember { mutableStateOf("Idle") }
    var isStreaming by remember { mutableStateOf(false) }

    val hasPermission = ContextCompat.checkSelfPermission(
        context, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text       = "Sony TV Mic",
                fontSize   = 28.sp,
                fontWeight = FontWeight.Bold
            )

            Spacer(Modifier.height(8.dp))

            Text(
                text     = "Streams your phone mic to the TV",
                fontSize = 14.sp,
                color    = Color.Gray
            )

            Spacer(Modifier.height(40.dp))

            OutlinedTextField(
                value         = tvIp,
                onValueChange = {
                    tvIp = it
                    prefs.edit().putString("tv_ip", it).apply()
                },
                label       = { Text("TV IP Address") },
                placeholder = { Text("192.168.x.x") },
                enabled     = !isStreaming,
                singleLine  = true,
                modifier    = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(24.dp))

            Button(
                onClick = {
                    if (!isStreaming) {
                        isStreaming = true
                        client.start(scope, tvIp) { s ->
                            status = s
                            if (s.startsWith("Error") || s == "Disconnected") {
                                isStreaming = false
                            }
                        }
                    } else {
                        client.stop()
                        isStreaming = false
                        status = "Idle"
                    }
                },
                enabled  = hasPermission && tvIp.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isStreaming) Color(0xFFB71C1C) else MaterialTheme.colorScheme.primary
                )
            ) {
                Text(
                    text     = if (isStreaming) "Stop" else "Start",
                    fontSize = 18.sp
                )
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text     = if (!hasPermission) "Microphone permission required" else status,
                fontSize = 16.sp,
                color    = when {
                    !hasPermission        -> Color(0xFFB71C1C)
                    status == "Streaming" -> Color(0xFF2E7D32)
                    status.startsWith("Error") -> Color(0xFFB71C1C)
                    else -> Color.Gray
                }
            )
        }
    }
}
```

- [ ] **Step 2: Build companion APK**

```bash
./gradlew :mic-companion:assembleDebug 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

APK at: `mic-companion/build/outputs/apk/debug/mic-companion-debug.apk`

- [ ] **Step 3: Commit**

```bash
git add mic-companion/src/main/java/com/sonytv/captions/mic/MainActivity.kt
git commit -m "feat: add companion phone app UI for remote mic streaming"
```

---

## Task 7: Build, install, and integration test

- [ ] **Step 1: Build both APKs**

```bash
./gradlew :app:assembleDebug :mic-companion:assembleDebug 2>&1 | tail -5
```
Expected: `BUILD SUCCESSFUL`

- [ ] **Step 2: Install TV APK**

```bash
adb -s 192.168.11.4:5555 shell am force-stop com.sonytv.captions
adb -s 192.168.11.4:5555 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s 192.168.11.4:5555 shell pm grant com.sonytv.captions android.permission.RECORD_AUDIO
```
Expected: `Success`

- [ ] **Step 3: Install phone APK on Android phone**

```bash
# List devices to find phone serial
adb devices

# Install on phone (replace PHONE_SERIAL with actual serial)
adb -s PHONE_SERIAL install -r mic-companion/build/outputs/apk/debug/mic-companion-debug.apk
adb -s PHONE_SERIAL shell pm grant com.sonytv.captions.mic android.permission.RECORD_AUDIO
```
Expected: `Success`

- [ ] **Step 4: Test on TV — verify Remote Mic appears in device list**

```bash
adb -s 192.168.11.4:5555 shell am start -n com.sonytv.captions/.MainActivity
```

On TV: open Settings screen → confirm "Remote Mic (Phone)" appears in the input device list alongside other devices.

- [ ] **Step 5: Test connection flow**

1. On TV: select "Remote Mic (Phone)" as input device
2. On TV: press Start — blue banner should show: `"Open TV Mic app on phone → 192.168.11.4:9876"`
3. On phone: open TV Mic app, enter `192.168.11.4`, press Start
4. On TV: banner turns green → "Phone mic connected"
5. Speak into phone mic

- [ ] **Step 6: Verify audio is being received by TV**

```bash
adb -s 192.168.11.4:5555 logcat -s "RemoteMicServer" "CaptionsViewModel" -d
```

Expected log lines:
```
RemoteMicServer: Phone connected: /192.168.x.x
CaptionsViewModel: flushAudioBuffer: queuing XXXXX PCM bytes (10.0s)
```

- [ ] **Step 7: Pull chunk and verify audio**

```bash
adb -s 192.168.11.4:5555 pull \
  /storage/emulated/0/Android/data/com.sonytv.captions/files/chunk_0.wav \
  ~/Downloads/chunk_0.wav
```

Open in QuickTime — should hear your voice.

- [ ] **Step 8: Test disconnect handling**

Stop the phone app mid-session. On TV: banner should update to "Phone disconnected — reconnect to resume". Restart phone app — should reconnect and show "Phone mic connected" again.

- [ ] **Step 9: Final commit**

```bash
git add .
git commit -m "feat: complete phone-as-mic remote input feature"
```
