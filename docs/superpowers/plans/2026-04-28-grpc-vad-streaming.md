# gRPC + Silero VAD Streaming Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the 10-second batch HTTP/REST pipeline with real-time Triton gRPC streaming + Silero VAD so captions appear ~400ms after speech onset.

**Architecture:** Each 400ms PCM chunk from `AudioCaptureManager` is converted to float32, split into 32ms frames for Silero VAD, and forwarded over a live Triton gRPC bidirectional stream only if speech is detected. VAD silence detection sends `IS_FINAL=true` to close one utterance; the client auto-opens a fresh session for the next speech burst.

**Tech Stack:** grpc-java 1.64 (OkHttp transport, TLS), protobuf-javalite 3.25.3, onnxruntime-android 1.18.0, Silero VAD v5 ONNX model, Triton KFServing V2 proto on `grpc.nvcf.nvidia.com:443`

---

## File Map

| Action | File | Responsibility |
|---|---|---|
| Create | `app/src/main/java/com/sonytv/captions/model/SupportedLanguage.kt` | Language enum (moved from SttApiModels) |
| Create | `app/src/main/java/com/sonytv/captions/audio/SileroVadDetector.kt` | ONNX VAD wrapper, frame-level speech probability |
| Create | `app/src/main/java/com/sonytv/captions/audio/AudioStreamProcessor.kt` | int16→float32 conversion, VAD state machine, event emission |
| Create | `app/src/main/java/com/sonytv/captions/grpc/TritonGrpcClient.kt` | gRPC stream lifecycle, tensor serialisation, transcript callback |
| Create | `app/src/main/proto/grpc_service.proto` | Triton KFServing V2 proto (compiled to Kotlin stubs) |
| Create | `app/src/main/assets/silero_vad.onnx` | Silero VAD v5 model (downloaded manually — see Task 0) |
| Create | `app/src/test/java/com/sonytv/captions/audio/AudioStreamProcessorTest.kt` | Unit tests with a fake VAD |
| Create | `app/src/test/java/com/sonytv/captions/grpc/TritonGrpcClientTest.kt` | Unit tests for request-building logic |
| Create | `app/src/androidTest/java/com/sonytv/captions/audio/SileroVadDetectorTest.kt` | Instrumented tests against the real ONNX model |
| Modify | `app/build.gradle.kts` | Add grpc-java, onnxruntime, protobuf plugin, update BuildConfig |
| Modify | `build.gradle.kts` | Add protobuf classpath plugin |
| Modify | `app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt` | Wire new pipeline; remove old batch logic |
| Modify | `app/src/main/java/com/sonytv/captions/ui/screens/SettingsScreen.kt` | Update import path for SupportedLanguage |
| Delete | `app/src/main/java/com/sonytv/captions/api/SttApiClient.kt` | Replaced by TritonGrpcClient |
| Delete | `app/src/main/java/com/sonytv/captions/api/SttApiModels.kt` | REST models no longer needed |
| Delete | `app/src/main/java/com/sonytv/captions/encoder/WavEncoder.kt` | Triton accepts float32, not WAV |
| Delete | `app/src/main/java/com/sonytv/captions/encoder/FlacEncoder.kt` | No longer used |

---

## Task 0: Download Silero VAD ONNX model (manual prerequisite)

This must be done before building. The ONNX model is not generated — it must be placed in assets.

- [ ] **Step 1: Download the model**

```bash
curl -L "https://github.com/snakers4/silero-vad/raw/master/src/silero_vad/data/silero_vad.onnx" \
     -o /Users/akash/Downloads/SonyTVCaptions/app/src/main/assets/silero_vad.onnx
```

Verify the file exists and is ~2MB:
```bash
ls -lh /Users/akash/Downloads/SonyTVCaptions/app/src/main/assets/silero_vad.onnx
```
Expected: file size between 1.5MB and 3MB.

---

## Task 1: Move SupportedLanguage to its own file

`SupportedLanguage` lives in `SttApiModels.kt` which will be deleted. Both `CaptionsViewModel` and `SettingsScreen` import it — the import path must change.

**Files:**
- Create: `app/src/main/java/com/sonytv/captions/model/SupportedLanguage.kt`
- Modify: `app/src/main/java/com/sonytv/captions/ui/screens/SettingsScreen.kt`
- Modify: `app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt`

- [ ] **Step 1: Create the new file**

Create `app/src/main/java/com/sonytv/captions/model/SupportedLanguage.kt`:

```kotlin
package com.sonytv.captions.model

enum class SupportedLanguage(val code: String, val displayName: String) {
    HINDI("hi", "Hindi"),
    ENGLISH("en", "English"),
    BENGALI("bn", "Bengali"),
    GUJARATI("gu", "Gujarati"),
    KANNADA("kn", "Kannada"),
    MALAYALAM("ml", "Malayalam"),
    MARATHI("mr", "Marathi"),
    ODIA("or", "Odia"),
    PUNJABI("pa", "Punjabi"),
    TAMIL("ta", "Tamil"),
    TELUGU("te", "Telugu"),
    URDU("ur", "Urdu");
}
```

- [ ] **Step 2: Update the import in SettingsScreen.kt**

Replace line 16:
```kotlin
import com.sonytv.captions.api.SupportedLanguage
```
With:
```kotlin
import com.sonytv.captions.model.SupportedLanguage
```

- [ ] **Step 3: Update the import in CaptionsViewModel.kt**

Replace:
```kotlin
import com.sonytv.captions.api.SupportedLanguage
```
With:
```kotlin
import com.sonytv.captions.model.SupportedLanguage
```

- [ ] **Step 4: Build to verify no import errors**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:compileDebugKotlin
```
Expected: BUILD SUCCESSFUL with no unresolved reference errors.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/model/SupportedLanguage.kt \
        app/src/main/java/com/sonytv/captions/ui/screens/SettingsScreen.kt \
        app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt
git commit -m "refactor: move SupportedLanguage to model package"
```

---

## Task 2: Gradle & BuildConfig setup

**Files:**
- Modify: `build.gradle.kts` (root)
- Modify: `app/build.gradle.kts`

- [ ] **Step 1: Add protobuf classpath to root build.gradle.kts**

In `/Users/akash/Downloads/SonyTVCaptions/build.gradle.kts`, add the protobuf plugin (apply false — applied per-module):

```kotlin
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    id("com.google.protobuf") version "0.9.4" apply false
}
```

- [ ] **Step 2: Apply the protobuf plugin and add dependencies in app/build.gradle.kts**

Replace the entire `app/build.gradle.kts` with:

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.google.protobuf") version "0.9.4"
}

android {
    namespace = "com.sonytv.captions"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sonytv.captions"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        debug {
            isDebuggable = true
            buildConfigField("String", "NVCF_API_KEY", "\"nvapi-REDACTED\"")
            buildConfigField("String", "NVCF_FUNCTION_ID", "\"9457fa8e-c73a-465a-9a80-b2eb40a34c5f\"")
        }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("String", "NVCF_API_KEY", "\"nvapi-REDACTED\"")
            buildConfigField("String", "NVCF_FUNCTION_ID", "\"9457fa8e-c73a-465a-9a80-b2eb40a34c5f\"")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
        }
    }
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.3"
    }
    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:1.64.0"
        }
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") {
                    option("lite")
                }
            }
            task.plugins {
                create("grpc") {
                    option("lite")
                }
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.tv.foundation)
    implementation(libs.androidx.tv.material)

    implementation(libs.androidx.navigation.compose)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)

    implementation(libs.gson)

    implementation(libs.kotlinx.coroutines.android)

    // gRPC
    implementation("io.grpc:grpc-okhttp:1.64.0")
    implementation("io.grpc:grpc-protobuf-lite:1.64.0")
    implementation("io.grpc:grpc-stub:1.64.0")
    implementation("com.google.protobuf:protobuf-javalite:3.25.3")
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")

    // ONNX Runtime
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.18.0")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
}
```

- [ ] **Step 3: Verify Gradle sync**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:dependencies --configuration debugRuntimeClasspath | grep -E "grpc|onnx"
```
Expected: Lines showing `grpc-okhttp`, `grpc-stub`, `onnxruntime-android`.

- [ ] **Step 4: Commit**

```bash
git add build.gradle.kts app/build.gradle.kts
git commit -m "build: add grpc-java, onnxruntime, protobuf plugin; update BuildConfig for NVCF"
```

---

## Task 3: Add grpc_service.proto

**Files:**
- Create: `app/src/main/proto/grpc_service.proto`

- [ ] **Step 1: Create the proto directory and file**

```bash
mkdir -p /Users/akash/Downloads/SonyTVCaptions/app/src/main/proto
```

Create `app/src/main/proto/grpc_service.proto`:

```proto
syntax = "proto3";

package inference;

option java_multiple_files = true;
option java_package = "inference";
option java_outer_classname = "GrpcService";

service GRPCInferenceService {
  rpc ModelStreamInfer(stream ModelInferRequest)
      returns (stream ModelStreamInferResponse) {}
}

message InferParameter {
  oneof parameter_choice {
    bool   bool_param   = 1;
    int64  int64_param  = 2;
    string string_param = 3;
  }
}

message InferTensorContents {
  repeated bool   bool_contents   = 1;
  repeated int32  int_contents    = 2;
  repeated int64  int64_contents  = 3;
  repeated uint32 uint_contents   = 4;
  repeated uint64 uint64_contents = 5;
  repeated float  fp32_contents   = 6;
  repeated double fp64_contents   = 7;
  repeated bytes  bytes_contents  = 8;
}

message ModelInferRequest {
  string model_name    = 1;
  string model_version = 2;
  string id            = 3;
  map<string, InferParameter> parameters = 4;

  repeated InferInputTensor           inputs  = 5;
  repeated InferRequestedOutputTensor outputs = 6;
  repeated bytes raw_input_contents           = 7;

  message InferInputTensor {
    string name     = 1;
    string datatype = 2;
    repeated int64 shape = 3;
    map<string, InferParameter> parameters = 4;
    InferTensorContents contents           = 5;
  }

  message InferRequestedOutputTensor {
    string name = 1;
    map<string, InferParameter> parameters = 2;
  }
}

message ModelInferResponse {
  string model_name    = 1;
  string model_version = 2;
  string id            = 3;
  map<string, InferParameter> parameters  = 4;
  repeated InferOutputTensor  outputs     = 5;
  repeated bytes raw_output_contents      = 6;

  message InferOutputTensor {
    string name     = 1;
    string datatype = 2;
    repeated int64 shape = 3;
    map<string, InferParameter> parameters = 4;
    InferTensorContents contents           = 5;
  }
}

message ModelStreamInferResponse {
  string             error_message  = 1;
  ModelInferResponse infer_response = 2;
}
```

- [ ] **Step 2: Verify proto compiles to Kotlin stubs**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:generateDebugProto
```
Expected: BUILD SUCCESSFUL. Generated stubs appear in `app/build/generated/source/proto/debug/java/inference/`.

- [ ] **Step 3: Commit**

```bash
git add app/src/main/proto/grpc_service.proto
git commit -m "feat: add Triton KFServing V2 grpc_service.proto"
```

---

## Task 4: SileroVadDetector

**Files:**
- Create: `app/src/main/java/com/sonytv/captions/audio/SileroVadDetector.kt`
- Create: `app/src/androidTest/java/com/sonytv/captions/audio/SileroVadDetectorTest.kt`

- [ ] **Step 1: Write the failing instrumented test first**

Create `app/src/androidTest/java/com/sonytv/captions/audio/SileroVadDetectorTest.kt`:

```kotlin
package com.sonytv.captions.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class SileroVadDetectorTest {

    private lateinit var vad: SileroVadDetector

    @Before
    fun setUp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        vad = SileroVadDetector(ctx)
    }

    @After
    fun tearDown() {
        vad.close()
    }

    @Test
    fun silence_returns_low_probability() {
        val silence = FloatArray(SileroVadDetector.FRAME_SAMPLES) { 0f }
        val prob = vad.speechProbability(silence)
        assertTrue("Expected prob < 0.5 for silence, got $prob", prob < 0.5f)
    }

    @Test
    fun voiced_tone_returns_high_probability() {
        // 200 Hz sine wave at 16 kHz amplitude 0.5 — resembles voiced speech
        val frame = FloatArray(SileroVadDetector.FRAME_SAMPLES) { i ->
            (0.5f * sin(2.0 * Math.PI * 200.0 * i / 16000.0)).toFloat()
        }
        var maxProb = 0f
        // Warm up the LSTM over several identical frames
        repeat(5) { maxProb = vad.speechProbability(frame) }
        assertTrue("Expected prob >= 0.5 for voiced tone, got $maxProb", maxProb >= 0.5f)
    }

    @Test
    fun reset_clears_lstm_state() {
        val voiced = FloatArray(SileroVadDetector.FRAME_SAMPLES) { i ->
            (0.5f * sin(2.0 * Math.PI * 200.0 * i / 16000.0)).toFloat()
        }
        repeat(10) { vad.speechProbability(voiced) }
        vad.reset()
        val silence = FloatArray(SileroVadDetector.FRAME_SAMPLES) { 0f }
        val probAfterReset = vad.speechProbability(silence)
        assertTrue("After reset, silence should be < 0.5, got $probAfterReset", probAfterReset < 0.5f)
    }
}
```

- [ ] **Step 2: Implement SileroVadDetector**

Create `app/src/main/java/com/sonytv/captions/audio/SileroVadDetector.kt`:

```kotlin
package com.sonytv.captions.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer

class SileroVadDetector(context: Context) {

    companion object {
        const val FRAME_SAMPLES = 512
        const val SPEECH_THRESHOLD = 0.5f
        private val SAMPLE_RATE_TENSOR = longArrayOf(16000L)
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    private var h = FloatArray(2 * 1 * 64)
    private var c = FloatArray(2 * 1 * 64)

    init {
        val bytes = context.assets.open("silero_vad.onnx").readBytes()
        session = env.createSession(bytes)
    }

    fun speechProbability(frame: FloatArray): Float {
        require(frame.size == FRAME_SAMPLES)

        val inputT  = OnnxTensor.createTensor(env, FloatBuffer.wrap(frame), longArrayOf(1, FRAME_SAMPLES.toLong()))
        val srT     = OnnxTensor.createTensor(env, LongBuffer.wrap(SAMPLE_RATE_TENSOR), longArrayOf(1))
        val hT      = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(2, 1, 64))
        val cT      = OnnxTensor.createTensor(env, FloatBuffer.wrap(c), longArrayOf(2, 1, 64))

        val result = session.run(mapOf("input" to inputT, "sr" to srT, "h" to hT, "c" to cT))

        val prob = (result["output"].get() as OnnxTensor).floatBuffer.get(0)

        val newH = FloatArray(128); (result["hn"].get() as OnnxTensor).floatBuffer.get(newH)
        val newC = FloatArray(128); (result["cn"].get() as OnnxTensor).floatBuffer.get(newC)
        h = newH
        c = newC

        inputT.close(); srT.close(); hT.close(); cT.close(); result.close()
        return prob
    }

    fun reset() {
        h = FloatArray(2 * 1 * 64)
        c = FloatArray(2 * 1 * 64)
    }

    fun close() = session.close()
}
```

- [ ] **Step 3: Run the instrumented tests on the device**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && \
  ./gradlew :app:connectedAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.sonytv.captions.audio.SileroVadDetectorTest
```
Expected: 3 tests PASSED.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/audio/SileroVadDetector.kt \
        app/src/androidTest/java/com/sonytv/captions/audio/SileroVadDetectorTest.kt \
        app/src/main/assets/silero_vad.onnx
git commit -m "feat: add SileroVadDetector with ONNX runtime"
```

---

## Task 5: AudioStreamProcessor

**Files:**
- Create: `app/src/main/java/com/sonytv/captions/audio/AudioStreamProcessor.kt`
- Create: `app/src/test/java/com/sonytv/captions/audio/AudioStreamProcessorTest.kt`

- [ ] **Step 1: Write the failing unit tests**

Create `app/src/test/java/com/sonytv/captions/audio/AudioStreamProcessorTest.kt`:

```kotlin
package com.sonytv.captions.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AudioStreamProcessorTest {

    private val emittedEvents = mutableListOf<StreamEvent>()
    private lateinit var fakeVad: SileroVadDetector
    private lateinit var processor: AudioStreamProcessor

    // Fake VAD that returns a configurable probability for every frame
    private var fakeSpeechProb = 0f

    @Before
    fun setUp() {
        fakeVad = object : SileroVadDetector {
            override fun speechProbability(frame: FloatArray) = fakeSpeechProb
            override fun reset() {}
            override fun close() {}
        }
        processor = AudioStreamProcessor(fakeVad) { emittedEvents.add(it) }
    }

    @Test
    fun silence_chunks_produce_no_events() {
        fakeSpeechProb = 0.0f
        repeat(10) { processor.processPcmChunk(silenceChunk()) }
        assertTrue(emittedEvents.isEmpty())
    }

    @Test
    fun speech_chunks_emit_SpeechChunk_after_onset() {
        fakeSpeechProb = 1.0f
        // First 2 chunks: onset counter building up (needs 3 consecutive speech frames = 96ms)
        // Each 400ms chunk has 12 frames, so onset is detected within the first chunk
        processor.processPcmChunk(silenceChunk()) // silence
        assertEquals(0, emittedEvents.filterIsInstance<StreamEvent.SpeechChunk>().size)

        fakeSpeechProb = 1.0f
        processor.processPcmChunk(silenceChunk()) // all-speech chunk triggers onset on frame 3
        val speechEvents = emittedEvents.filterIsInstance<StreamEvent.SpeechChunk>()
        assertTrue("Expected SpeechChunk after onset, got ${emittedEvents.size} events", speechEvents.isNotEmpty())
    }

    @Test
    fun silence_after_speech_emits_UtteranceEnd_after_hangover() {
        // Establish speaking state
        fakeSpeechProb = 1.0f
        repeat(3) { processor.processPcmChunk(silenceChunk()) }
        emittedEvents.clear()

        // Switch to silence — hangover is 9 frames (288ms); each chunk is 12 frames
        // So one silence chunk (12 frames > 9) should trigger utterance end
        fakeSpeechProb = 0.0f
        processor.processPcmChunk(silenceChunk())

        assertTrue(
            "Expected UtteranceEnd in ${emittedEvents.map { it::class.simpleName }}",
            emittedEvents.any { it is StreamEvent.UtteranceEnd }
        )
    }

    @Test
    fun reset_clears_state_to_silence() {
        fakeSpeechProb = 1.0f
        repeat(3) { processor.processPcmChunk(silenceChunk()) }
        processor.reset()
        emittedEvents.clear()

        fakeSpeechProb = 0.0f
        processor.processPcmChunk(silenceChunk())
        assertTrue("After reset, silence should produce no events", emittedEvents.isEmpty())
    }

    // 400ms of silence = AudioCaptureManager.CHUNK_BYTES = 12800 bytes (16kHz mono PCM16)
    private fun silenceChunk() = ByteArray(12800)
}
```

Note: `SileroVadDetector` must be an `interface` (or `open class`) for the fake to work — see implementation step.

- [ ] **Step 2: Implement StreamEvent and AudioStreamProcessor**

Create `app/src/main/java/com/sonytv/captions/audio/AudioStreamProcessor.kt`:

```kotlin
package com.sonytv.captions.audio

sealed class StreamEvent {
    data class SpeechChunk(val samples: FloatArray) : StreamEvent()
    object UtteranceEnd : StreamEvent()
}

class AudioStreamProcessor(
    private val vad: SileroVadDetector,
    private val onEvent: (StreamEvent) -> Unit
) {
    companion object {
        private const val SPEECH_ONSET_FRAMES  = 3
        private const val HANGOVER_FRAMES      = 9
        private const val MIN_UTTERANCE_FRAMES = 6
        private const val MAX_UTTERANCE_MS     = 30_000L
    }

    private enum class State { SILENCE, SPEAKING }

    private var state              = State.SILENCE
    private var speechOnsetCount   = 0
    private var silenceHangover    = 0
    private var utteranceFrames    = 0
    private var utteranceStartMs   = 0L
    private var frameCarry         = FloatArray(0)

    fun processPcmChunk(pcmBytes: ByteArray) {
        val newFloats = pcm16ToFloat32(pcmBytes)
        val all = frameCarry + newFloats
        val frameCount = all.size / SileroVadDetector.FRAME_SAMPLES
        val framesEnd  = frameCount * SileroVadDetector.FRAME_SAMPLES
        frameCarry = all.copyOfRange(framesEnd, all.size)

        for (i in 0 until frameCount) {
            val frame = all.copyOfRange(
                i * SileroVadDetector.FRAME_SAMPLES,
                (i + 1) * SileroVadDetector.FRAME_SAMPLES
            )
            processFrame(frame)
        }

        if (state == State.SPEAKING) {
            onEvent(StreamEvent.SpeechChunk(newFloats))
            if (utteranceStartMs > 0 && System.currentTimeMillis() - utteranceStartMs > MAX_UTTERANCE_MS) {
                finishUtterance()
            }
        }
    }

    private fun processFrame(frame: FloatArray) {
        val isSpeech = vad.speechProbability(frame) >= SileroVadDetector.SPEECH_THRESHOLD
        when (state) {
            State.SILENCE -> {
                if (isSpeech) {
                    speechOnsetCount++
                    if (speechOnsetCount >= SPEECH_ONSET_FRAMES) {
                        state = State.SPEAKING
                        speechOnsetCount = 0
                        silenceHangover  = 0
                        utteranceFrames  = 0
                        utteranceStartMs = System.currentTimeMillis()
                    }
                } else {
                    speechOnsetCount = 0
                }
            }
            State.SPEAKING -> {
                utteranceFrames++
                if (!isSpeech) {
                    silenceHangover++
                    if (silenceHangover >= HANGOVER_FRAMES) finishUtterance()
                } else {
                    silenceHangover = 0
                }
            }
        }
    }

    private fun finishUtterance() {
        if (utteranceFrames >= MIN_UTTERANCE_FRAMES) onEvent(StreamEvent.UtteranceEnd)
        state            = State.SILENCE
        speechOnsetCount = 0
        silenceHangover  = 0
        utteranceFrames  = 0
        utteranceStartMs = 0L
    }

    fun reset() {
        state            = State.SILENCE
        speechOnsetCount = 0
        silenceHangover  = 0
        utteranceFrames  = 0
        utteranceStartMs = 0L
        frameCarry       = FloatArray(0)
        vad.reset()
    }

    private fun pcm16ToFloat32(pcmBytes: ByteArray): FloatArray {
        val out = FloatArray(pcmBytes.size / 2)
        for (i in out.indices) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort().toFloat() / 32768f
        }
        return out
    }
}
```

- [ ] **Step 3: Extract SileroVadDetector as an interface**

To allow faking in unit tests, convert `SileroVadDetector` to implement an interface. Open `SileroVadDetector.kt` and add:

```kotlin
interface SileroVadDetector {
    fun speechProbability(frame: FloatArray): Float
    fun reset()
    fun close()

    companion object {
        const val FRAME_SAMPLES     = 512
        const val SPEECH_THRESHOLD  = 0.5f
    }
}
```

Rename the current class to `SileroVadDetectorImpl` and have it implement `SileroVadDetector`. The full updated file:

```kotlin
package com.sonytv.captions.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer

interface SileroVadDetector {
    fun speechProbability(frame: FloatArray): Float
    fun reset()
    fun close()

    companion object {
        const val FRAME_SAMPLES    = 512
        const val SPEECH_THRESHOLD = 0.5f
    }
}

class SileroVadDetectorImpl(context: Context) : SileroVadDetector {

    private companion object {
        val SAMPLE_RATE_TENSOR = longArrayOf(16000L)
    }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession

    private var h = FloatArray(2 * 1 * 64)
    private var c = FloatArray(2 * 1 * 64)

    init {
        val bytes = context.assets.open("silero_vad.onnx").readBytes()
        session = env.createSession(bytes)
    }

    override fun speechProbability(frame: FloatArray): Float {
        require(frame.size == SileroVadDetector.FRAME_SAMPLES)

        val inputT = OnnxTensor.createTensor(env, FloatBuffer.wrap(frame), longArrayOf(1, SileroVadDetector.FRAME_SAMPLES.toLong()))
        val srT    = OnnxTensor.createTensor(env, LongBuffer.wrap(SAMPLE_RATE_TENSOR), longArrayOf(1))
        val hT     = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), longArrayOf(2, 1, 64))
        val cT     = OnnxTensor.createTensor(env, FloatBuffer.wrap(c), longArrayOf(2, 1, 64))

        val result = session.run(mapOf("input" to inputT, "sr" to srT, "h" to hT, "c" to cT))

        val prob = (result["output"].get() as OnnxTensor).floatBuffer.get(0)
        val newH = FloatArray(128); (result["hn"].get() as OnnxTensor).floatBuffer.get(newH)
        val newC = FloatArray(128); (result["cn"].get() as OnnxTensor).floatBuffer.get(newC)
        h = newH; c = newC

        inputT.close(); srT.close(); hT.close(); cT.close(); result.close()
        return prob
    }

    override fun reset() {
        h = FloatArray(2 * 1 * 64)
        c = FloatArray(2 * 1 * 64)
    }

    override fun close() = session.close()
}
```

Update `SileroVadDetectorTest` to instantiate `SileroVadDetectorImpl(ctx)` instead of `SileroVadDetector(ctx)`.

- [ ] **Step 4: Run the unit tests**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:testDebugUnitTest \
  --tests "com.sonytv.captions.audio.AudioStreamProcessorTest"
```
Expected: 4 tests PASSED.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/audio/SileroVadDetector.kt \
        app/src/main/java/com/sonytv/captions/audio/AudioStreamProcessor.kt \
        app/src/test/java/com/sonytv/captions/audio/AudioStreamProcessorTest.kt \
        app/src/androidTest/java/com/sonytv/captions/audio/SileroVadDetectorTest.kt
git commit -m "feat: add SileroVadDetector interface + AudioStreamProcessor with VAD state machine"
```

---

## Task 6: TritonGrpcClient

**Files:**
- Create: `app/src/main/java/com/sonytv/captions/grpc/TritonGrpcClient.kt`
- Create: `app/src/test/java/com/sonytv/captions/grpc/TritonGrpcClientTest.kt`

- [ ] **Step 1: Write the failing unit test for request building**

Create `app/src/test/java/com/sonytv/captions/grpc/TritonGrpcClientTest.kt`:

```kotlin
package com.sonytv.captions.grpc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TritonGrpcClientTest {

    @Test
    fun buildRequest_sets_correct_model_name_and_id() {
        val req = TritonGrpcClient.buildRequest(
            samples   = FloatArray(6400) { 0.1f },
            isFinal   = false,
            requestId = "chunk-1",
            sessionId = "test-session",
            langId    = "hi"
        )
        assertEquals("asr_streaming", req.modelName)
        assertEquals("chunk-1", req.id)
    }

    @Test
    fun buildRequest_audio_chunk_tensor_has_correct_shape_and_size() {
        val samples = FloatArray(6400) { 0.5f }
        val req = TritonGrpcClient.buildRequest(
            samples = samples, isFinal = false,
            requestId = "chunk-1", sessionId = "s", langId = "hi"
        )
        val audioTensor = req.inputsList.first { it.name == "AUDIO_CHUNK" }
        assertEquals("FP32", audioTensor.datatype)
        assertEquals(6400L, audioTensor.shapeList[0])
        assertEquals(6400, audioTensor.contents.fp32ContentsList.size)
    }

    @Test
    fun buildRequest_is_final_true_sets_bool_tensor() {
        val req = TritonGrpcClient.buildRequest(
            samples = FloatArray(512), isFinal = true,
            requestId = "chunk-9", sessionId = "s", langId = "hi"
        )
        val isFinalTensor = req.inputsList.first { it.name == "IS_FINAL" }
        assertTrue(isFinalTensor.contents.boolContentsList[0])
    }

    @Test
    fun buildRequest_session_id_tensor_contains_session_value() {
        val req = TritonGrpcClient.buildRequest(
            samples = FloatArray(512), isFinal = false,
            requestId = "chunk-1", sessionId = "my-session-uuid", langId = "ta"
        )
        val sessionTensor = req.inputsList.first { it.name == "SESSION_ID" }
        assertEquals("my-session-uuid", sessionTensor.contents.bytesContentsList[0].toStringUtf8())
    }

    @Test
    fun buildRequest_outputs_include_partial_transcript_and_session_closed() {
        val req = TritonGrpcClient.buildRequest(
            samples = FloatArray(512), isFinal = false,
            requestId = "chunk-1", sessionId = "s", langId = "hi"
        )
        val outputNames = req.outputsList.map { it.name }
        assertTrue("PARTIAL_TRANSCRIPT" in outputNames)
        assertTrue("SESSION_CLOSED" in outputNames)
    }
}
```

- [ ] **Step 2: Run the test to see it fail**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:testDebugUnitTest \
  --tests "com.sonytv.captions.grpc.TritonGrpcClientTest"
```
Expected: FAIL — `TritonGrpcClient` does not exist yet.

- [ ] **Step 3: Implement TritonGrpcClient**

Create `app/src/main/java/com/sonytv/captions/grpc/TritonGrpcClient.kt`:

```kotlin
package com.sonytv.captions.grpc

import android.util.Log
import com.google.protobuf.ByteString
import com.sonytv.captions.BuildConfig
import inference.GRPCInferenceServiceGrpc
import inference.ModelInferRequest
import inference.ModelInferResponse
import inference.ModelStreamInferResponse
import inference.InferTensorContents
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.okhttp.OkHttpChannelBuilder
import io.grpc.stub.MetadataUtils
import io.grpc.stub.StreamObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val TAG         = "TritonGrpcClient"
private const val MODEL_NAME  = "asr_streaming"
private const val GRPC_HOST   = "grpc.nvcf.nvidia.com"
private const val GRPC_PORT   = 443

class TritonGrpcClient(
    private val scope: CoroutineScope,
    var onTranscript: ((text: String, isFinal: Boolean) -> Unit)? = null,
    var onError: ((message: String, retryable: Boolean) -> Unit)? = null
) {
    private var channel: ManagedChannel? = null
    private var requestStream: StreamObserver<ModelInferRequest>? = null
    private val chunkCounter  = AtomicInteger(0)
    private val sessionClosed = AtomicBoolean(true)
    private var langId        = "hi"
    private var sessionId     = ""

    fun connect(language: String) {
        langId = language
        openChannel()
    }

    fun disconnect() {
        requestStream?.onCompleted()
        requestStream = null
        channel?.shutdown()
        channel = null
        sessionClosed.set(true)
        Log.d(TAG, "Disconnected")
    }

    fun setLanguage(language: String) {
        langId = language
    }

    fun sendSpeechChunk(samples: FloatArray) {
        ensureSessionOpen()
        val requestId = "chunk-${chunkCounter.incrementAndGet()}"
        val req = buildRequest(samples, isFinal = false, requestId = requestId,
                               sessionId = sessionId, langId = langId)
        requestStream?.onNext(req)
        Log.v(TAG, "Sent $requestId samples=${samples.size}")
    }

    fun sendUtteranceEnd() {
        if (sessionClosed.get()) return
        val requestId = "chunk-${chunkCounter.incrementAndGet()}"
        val req = buildRequest(FloatArray(FLUSH_SAMPLES), isFinal = true,
                               requestId = requestId, sessionId = sessionId, langId = langId)
        requestStream?.onNext(req)
        Log.d(TAG, "Sent IS_FINAL for utterance end ($requestId)")
    }

    // ---- Internal -----------------------------------------------------------

    private fun ensureSessionOpen() {
        if (sessionClosed.get() || requestStream == null) {
            openStreamSession()
        }
    }

    private fun openChannel() {
        channel?.shutdown()
        val authKey  = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
        val funcKey  = Metadata.Key.of("function-id",   Metadata.ASCII_STRING_MARSHALLER)
        val headers  = Metadata().apply {
            put(authKey, "Bearer ${BuildConfig.NVCF_API_KEY}")
            put(funcKey, BuildConfig.NVCF_FUNCTION_ID)
        }
        channel = OkHttpChannelBuilder.forAddress(GRPC_HOST, GRPC_PORT)
            .useTransportSecurity()
            .intercept(MetadataUtils.newAttachHeadersInterceptor(headers))
            .build()
        openStreamSession()
    }

    private fun openStreamSession() {
        val ch = channel ?: return
        sessionId = UUID.randomUUID().toString()
        chunkCounter.set(0)
        sessionClosed.set(false)

        val stub = GRPCInferenceServiceGrpc.newStub(ch)

        requestStream = stub.modelStreamInfer(object : StreamObserver<ModelStreamInferResponse> {
            override fun onNext(response: ModelStreamInferResponse) = handleResponse(response)
            override fun onError(t: Throwable) {
                val status    = Status.fromThrowable(t)
                val retryable = status.code == Status.Code.UNAVAILABLE ||
                                status.code == Status.Code.DEADLINE_EXCEEDED
                Log.e(TAG, "Stream error: ${status.code} — ${status.description}")
                sessionClosed.set(true)
                scope.launch(Dispatchers.Main) {
                    onError?.invoke("${status.code}: ${status.description ?: t.message}", retryable)
                }
            }
            override fun onCompleted() {
                Log.d(TAG, "Stream completed")
                sessionClosed.set(true)
            }
        })
        Log.d(TAG, "New session: $sessionId lang=$langId")
    }

    private fun handleResponse(response: ModelStreamInferResponse) {
        if (response.errorMessage.isNotEmpty()) {
            Log.e(TAG, "Inference error: ${response.errorMessage}")
            scope.launch(Dispatchers.Main) { onError?.invoke(response.errorMessage, false) }
            return
        }

        val outputs = response.inferResponse.outputsList.associateBy { it.name }

        // Triton may return data in raw_output_contents or typed contents
        val transcript = extractTranscript(response.inferResponse, outputs) ?: return
        val isFinal    = extractBool(response.inferResponse, outputs, "SESSION_CLOSED")

        if (isFinal) sessionClosed.set(true)

        if (transcript.isNotBlank()) {
            Log.d(TAG, "Transcript: \"$transcript\" isFinal=$isFinal")
            scope.launch(Dispatchers.Main) { onTranscript?.invoke(transcript, isFinal) }
        }
    }

    private fun extractTranscript(
        resp: ModelInferResponse,
        outputs: Map<String, ModelInferResponse.InferOutputTensor>
    ): String? {
        // Try typed contents first, fall back to raw_output_contents
        val typed = outputs["PARTIAL_TRANSCRIPT"]
            ?.contents?.bytesContentsList?.firstOrNull()?.toStringUtf8()?.trim()
        if (!typed.isNullOrBlank()) return typed

        val rawList = resp.rawOutputContentsList
        if (rawList.isEmpty()) return null
        val idx = resp.outputsList.indexOfFirst { it.name == "PARTIAL_TRANSCRIPT" }
        if (idx < 0 || idx >= rawList.size) return null
        return decodeBytesRaw(rawList[idx].toByteArray()).trim()
    }

    private fun extractBool(
        resp: ModelInferResponse,
        outputs: Map<String, ModelInferResponse.InferOutputTensor>,
        name: String
    ): Boolean {
        val typed = outputs[name]?.contents?.boolContentsList?.firstOrNull()
        if (typed != null) return typed

        val rawList = resp.rawOutputContentsList
        val idx = resp.outputsList.indexOfFirst { it.name == name }
        if (idx < 0 || idx >= rawList.size) return false
        return rawList[idx].byteAt(0) != 0.toByte()
    }

    /** Triton BYTES raw format: 4-byte LE uint32 length prefix + string bytes. */
    private fun decodeBytesRaw(raw: ByteArray): String {
        if (raw.size < 4) return ""
        val len = (raw[0].toInt() and 0xFF) or
                  ((raw[1].toInt() and 0xFF) shl 8) or
                  ((raw[2].toInt() and 0xFF) shl 16) or
                  ((raw[3].toInt() and 0xFF) shl 24)
        if (len <= 0 || 4 + len > raw.size) return ""
        return String(raw, 4, len, Charsets.UTF_8)
    }

    // ---- Static helpers (internal for testing) ------------------------------

    internal companion object {
        private const val FLUSH_SAMPLES = 512

        fun buildRequest(
            samples: FloatArray,
            isFinal: Boolean,
            requestId: String,
            sessionId: String,
            langId: String
        ): ModelInferRequest = ModelInferRequest.newBuilder()
            .setModelName(MODEL_NAME)
            .setModelVersion("1")
            .setId(requestId)
            .addInputs(floatTensor("AUDIO_CHUNK", samples))
            .addInputs(stringTensor("SESSION_ID", sessionId))
            .addInputs(stringTensor("LANG_ID", langId))
            .addInputs(boolTensor("IS_FINAL", isFinal))
            .addInputs(stringTensor("HOTWORD_LIST", ""))
            .addInputs(floatTensor("HOTWORD_WEIGHT", floatArrayOf(20.0f)))
            .addInputs(floatTensor("ALPHA", floatArrayOf(1.0f)))
            .addInputs(floatTensor("BETA", floatArrayOf(0.0f)))
            .addOutputs(outTensor("PARTIAL_TRANSCRIPT"))
            .addOutputs(outTensor("SESSION_NUM_SAMPLES"))
            .addOutputs(outTensor("SESSION_CLOSED"))
            .build()

        private fun floatTensor(name: String, data: FloatArray) =
            ModelInferRequest.InferInputTensor.newBuilder()
                .setName(name).setDatatype("FP32")
                .addShape(data.size.toLong())
                .setContents(InferTensorContents.newBuilder().addAllFp32Contents(data.toList()))
                .build()

        private fun stringTensor(name: String, value: String) =
            ModelInferRequest.InferInputTensor.newBuilder()
                .setName(name).setDatatype("BYTES").addShape(1)
                .setContents(InferTensorContents.newBuilder()
                    .addBytesContents(ByteString.copyFromUtf8(value)))
                .build()

        private fun boolTensor(name: String, value: Boolean) =
            ModelInferRequest.InferInputTensor.newBuilder()
                .setName(name).setDatatype("BOOL").addShape(1)
                .setContents(InferTensorContents.newBuilder().addBoolContents(value))
                .build()

        private fun outTensor(name: String) =
            ModelInferRequest.InferRequestedOutputTensor.newBuilder().setName(name).build()
    }
}

```

- [ ] **Step 4: Run the unit tests**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:testDebugUnitTest \
  --tests "com.sonytv.captions.grpc.TritonGrpcClientTest"
```
Expected: 5 tests PASSED.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/grpc/TritonGrpcClient.kt \
        app/src/test/java/com/sonytv/captions/grpc/TritonGrpcClientTest.kt
git commit -m "feat: add TritonGrpcClient with Triton KFServing V2 bidirectional stream"
```

---

## Task 7: Update CaptionsViewModel

**Files:**
- Modify: `app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt`

- [ ] **Step 1: Replace CaptionsViewModel.kt entirely**

```kotlin
package com.sonytv.captions.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sonytv.captions.BuildConfig
import com.sonytv.captions.audio.AudioCaptureManager
import com.sonytv.captions.audio.AudioInputDevice
import com.sonytv.captions.audio.AudioStreamProcessor
import com.sonytv.captions.audio.CaptureState
import com.sonytv.captions.audio.REMOTE_MIC_DEVICE_ID
import com.sonytv.captions.audio.REMOTE_MIC_DEVICE_TYPE
import com.sonytv.captions.audio.REMOTE_MIC_PORT
import com.sonytv.captions.audio.RemoteMicServer
import com.sonytv.captions.audio.SileroVadDetectorImpl
import com.sonytv.captions.audio.StreamEvent
import com.sonytv.captions.grpc.TritonGrpcClient
import com.sonytv.captions.model.SupportedLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "CaptionsViewModel"
private const val MAX_CAPTION_LINES = 8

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
    val remoteMicIp: String? = null,
    val phoneConnected: Boolean = false
)

class CaptionsViewModel(application: Application) : AndroidViewModel(application) {

    private val audioManager    = AudioCaptureManager(application)
    private val remoteMicServer = RemoteMicServer()
    private val vad             = SileroVadDetectorImpl(application)

    private val tritonClient = TritonGrpcClient(
        scope = viewModelScope,
        onTranscript = { text, isFinal -> handleTranscript(text, isFinal) },
        onError      = { msg, retryable ->
            _uiState.update { it.copy(connectionOk = false, errorMessage = msg) }
            Log.w(TAG, "gRPC error (retryable=$retryable): $msg")
        }
    )

    private val streamProcessor = AudioStreamProcessor(vad) { event ->
        when (event) {
            is StreamEvent.SpeechChunk -> tritonClient.sendSpeechChunk(event.samples)
            is StreamEvent.UtteranceEnd -> tritonClient.sendUtteranceEnd()
        }
    }

    private val remoteMicDevice = AudioInputDevice(
        id = REMOTE_MIC_DEVICE_ID, name = "Remote Mic (Phone)", type = REMOTE_MIC_DEVICE_TYPE
    )

    private val _uiState = MutableStateFlow(CaptionsUiState())
    val uiState: StateFlow<CaptionsUiState> = _uiState.asStateFlow()

    val captureState: StateFlow<CaptureState> = audioManager.captureState
        .stateIn(viewModelScope, SharingStarted.Lazily, CaptureState.Idle)

    init {
        refreshDevices()
        observeCaptureState()
    }

    override fun onCleared() {
        super.onCleared()
        audioManager.stopCapture()
        remoteMicServer.stop()
        tritonClient.disconnect()
        vad.close()
    }

    fun startRecording() {
        if (_uiState.value.isRecording) return
        Log.d(TAG, "startRecording()")

        val lang = _uiState.value.selectedLanguage.code
        streamProcessor.reset()
        tritonClient.connect(lang)

        _uiState.update {
            it.copy(isRecording = true, statusMessage = "Recording…", errorMessage = null)
        }

        audioManager.startCapture(viewModelScope) { pcmChunk ->
            viewModelScope.launch(Dispatchers.Default) {
                streamProcessor.processPcmChunk(pcmChunk)
            }
        }
    }

    fun startRemoteCapture() {
        if (_uiState.value.isRecording) return
        Log.d(TAG, "startRemoteCapture()")

        val lang = _uiState.value.selectedLanguage.code
        val ip   = remoteMicServer.getLocalIpAddress()
        streamProcessor.reset()
        tritonClient.connect(lang)

        _uiState.update {
            it.copy(
                isRecording    = true,
                remoteMicIp    = ip,
                phoneConnected = false,
                statusMessage  = "Connect phone to: $ip:$REMOTE_MIC_PORT",
                errorMessage   = null
            )
        }

        remoteMicServer.start(
            scope             = viewModelScope,
            onPhoneConnected  = { _uiState.update { it.copy(phoneConnected = true, statusMessage = "Recording…") } },
            onPhoneDisconnected = { _uiState.update { it.copy(phoneConnected = false, statusMessage = "Phone disconnected — reconnect to resume") } },
            onChunkReady      = { pcmChunk ->
                viewModelScope.launch(Dispatchers.Default) {
                    streamProcessor.processPcmChunk(pcmChunk)
                }
            }
        )
    }

    fun stopRecording() {
        if (!_uiState.value.isRecording) return
        Log.d(TAG, "stopRecording()")
        audioManager.stopCapture()
        tritonClient.sendUtteranceEnd()
        tritonClient.disconnect()
        _uiState.update { it.copy(isRecording = false, statusMessage = "Stopped") }
    }

    fun stopRemoteCapture() {
        if (!_uiState.value.isRecording) return
        Log.d(TAG, "stopRemoteCapture()")
        remoteMicServer.stop()
        tritonClient.sendUtteranceEnd()
        tritonClient.disconnect()
        _uiState.update {
            it.copy(
                isRecording    = false,
                phoneConnected = false,
                remoteMicIp    = null,
                statusMessage  = "Stopped"
            )
        }
    }

    fun toggleRecording() {
        val isRemote = _uiState.value.selectedDevice?.type == REMOTE_MIC_DEVICE_TYPE
        if (_uiState.value.isRecording) {
            if (isRemote) stopRemoteCapture() else stopRecording()
        } else {
            if (isRemote) startRemoteCapture() else startRecording()
        }
    }

    fun increaseFontSize() = _uiState.update { it.copy(fontSize = (it.fontSize + 4f).coerceAtMost(72f)) }
    fun decreaseFontSize() = _uiState.update { it.copy(fontSize = (it.fontSize - 4f).coerceAtLeast(16f)) }
    fun toggleAutoScroll() = _uiState.update { it.copy(autoScroll = !it.autoScroll) }
    fun clearCaptions()    = _uiState.update { it.copy(captionLines = emptyList(), currentLine = "") }

    fun setLanguage(language: SupportedLanguage) {
        tritonClient.setLanguage(language.code)
        _uiState.update { it.copy(selectedLanguage = language) }
    }

    fun selectDevice(device: AudioInputDevice) {
        audioManager.selectDevice(device)
        _uiState.update { it.copy(selectedDevice = device) }
    }

    fun refreshDevices() {
        audioManager.refreshDevices()
        val currentSelected = _uiState.value.selectedDevice
        val newSelected = if (currentSelected?.type == REMOTE_MIC_DEVICE_TYPE) {
            currentSelected
        } else {
            audioManager.selectedDevice.value
        }
        _uiState.update {
            it.copy(
                availableDevices = audioManager.availableDevices.value
                    .filter { d -> d.type != REMOTE_MIC_DEVICE_TYPE } + remoteMicDevice,
                selectedDevice = newSelected
            )
        }
    }

    private fun handleTranscript(text: String, isFinal: Boolean) {
        if (isFinal) {
            _uiState.update { state ->
                val lines = (state.captionLines + text).takeLast(MAX_CAPTION_LINES)
                state.copy(captionLines = lines, currentLine = "", connectionOk = true, errorMessage = null)
            }
        } else {
            _uiState.update { it.copy(currentLine = text, connectionOk = true, errorMessage = null) }
        }
    }

    private fun observeCaptureState() {
        viewModelScope.launch {
            audioManager.captureState.collect { state ->
                if (state is CaptureState.Error) {
                    _uiState.update {
                        it.copy(isRecording = false, statusMessage = "Mic error", errorMessage = state.message)
                    }
                }
            }
        }
    }
}
```

- [ ] **Step 2: Build to verify no compile errors**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:compileDebugKotlin
```
Expected: BUILD SUCCESSFUL with zero errors.

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/sonytv/captions/viewmodel/CaptionsViewModel.kt
git commit -m "feat: wire CaptionsViewModel to TritonGrpcClient + AudioStreamProcessor"
```

---

## Task 8: Delete dead code and final build

**Files:**
- Delete: `app/src/main/java/com/sonytv/captions/api/SttApiClient.kt`
- Delete: `app/src/main/java/com/sonytv/captions/api/SttApiModels.kt`
- Delete: `app/src/main/java/com/sonytv/captions/encoder/WavEncoder.kt`
- Delete: `app/src/main/java/com/sonytv/captions/encoder/FlacEncoder.kt`

- [ ] **Step 1: Delete the REST and encoder files**

```bash
cd /Users/akash/Downloads/SonyTVCaptions
rm app/src/main/java/com/sonytv/captions/api/SttApiClient.kt
rm app/src/main/java/com/sonytv/captions/api/SttApiModels.kt
rm app/src/main/java/com/sonytv/captions/encoder/WavEncoder.kt
rm app/src/main/java/com/sonytv/captions/encoder/FlacEncoder.kt
```

- [ ] **Step 2: Delete the now-empty api package directory if empty**

```bash
rmdir app/src/main/java/com/sonytv/captions/api 2>/dev/null || true
rmdir app/src/main/java/com/sonytv/captions/encoder 2>/dev/null || true
```

- [ ] **Step 3: Full debug build**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:assembleDebug
```
Expected: BUILD SUCCESSFUL. APK at `app/build/outputs/apk/debug/app-debug.apk`.

- [ ] **Step 4: Run all unit tests**

```bash
cd /Users/akash/Downloads/SonyTVCaptions && ./gradlew :app:testDebugUnitTest
```
Expected: All unit tests PASS.

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "feat: remove REST/WAV/FLAC dead code — pipeline fully migrated to gRPC + VAD"
```

---

## Verification Checklist

After all tasks complete, verify on device:

- [ ] App installs and launches on Sony TV (`adb install app/build/outputs/apk/debug/app-debug.apk`)
- [ ] Select a language in Settings → captions appear within ~1s of speech
- [ ] Silence suppression works — no transcript noise during TV audio playback
- [ ] Remote mic path works: phone connects, speech appears as captions
- [ ] Stopping recording sends final flush — last partial transcript is committed
- [ ] Language switch mid-session works (new utterance uses new lang code)
