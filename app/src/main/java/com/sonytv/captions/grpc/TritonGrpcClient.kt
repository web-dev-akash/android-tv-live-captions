package com.sonytv.captions.grpc

import android.util.Log
import com.google.protobuf.ByteString
import com.sonytv.captions.BuildConfig
import inference.GRPCInferenceServiceGrpc
import inference.InferTensorContents
import inference.ModelInferRequest
import inference.ModelInferResponse
import inference.ModelStreamInferResponse
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.okhttp.OkHttpChannelBuilder
import io.grpc.stub.MetadataUtils
import io.grpc.stub.StreamObserver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val TAG        = "TritonGrpcClient"
private const val MODEL_NAME = "asr_streaming"
private const val GRPC_HOST  = "grpc.nvcf.nvidia.com"
private const val GRPC_PORT  = 443

class TritonGrpcClient(
    private val scope: CoroutineScope,
    var onTranscript: ((text: String, isFinal: Boolean) -> Unit)? = null,
    var onError: ((message: String, retryable: Boolean) -> Unit)? = null
) {
    private var channel: ManagedChannel? = null
    private var requestStream: StreamObserver<ModelInferRequest>? = null
    private val chunkCounter  = AtomicInteger(0)
    private val sessionClosed = AtomicBoolean(true)
    private val active        = AtomicBoolean(false)
    private val lastChunkSentMs = AtomicLong(0L)
    private var langId        = "hi"
    private var sessionId     = ""

    fun connect(language: String) {
        langId = language
        active.set(true)
        openChannel()
    }

    fun disconnect() {
        active.set(false)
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
        if (!active.get()) return
        ensureSessionOpen()
        val requestId = "chunk-${chunkCounter.incrementAndGet()}"
        lastChunkSentMs.set(System.currentTimeMillis())
        requestStream?.onNext(
            buildRequest(samples, isFinal = false, requestId = requestId,
                         sessionId = sessionId, langId = langId)
        )
        Log.v(TAG, "Sent $requestId samples=${samples.size}")
    }

    fun sendUtteranceEnd() {
        if (!active.get() || sessionClosed.get()) return
        val requestId = "chunk-${chunkCounter.incrementAndGet()}"
        lastChunkSentMs.set(System.currentTimeMillis())
        requestStream?.onNext(
            buildRequest(FloatArray(FLUSH_SAMPLES), isFinal = true,
                         requestId = requestId, sessionId = sessionId, langId = langId)
        )
        Log.d(TAG, "Sent IS_FINAL ($requestId)")
    }

    // ---- Internal -----------------------------------------------------------

    private fun ensureSessionOpen() {
        if (sessionClosed.get() || requestStream == null) openStreamSession()
    }

    private fun openChannel() {
        channel?.shutdown()
        val authKey = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)
        val funcKey = Metadata.Key.of("function-id",   Metadata.ASCII_STRING_MARSHALLER)
        val headers = Metadata().apply {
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
        val thisSessionId = UUID.randomUUID().toString()
        sessionId = thisSessionId
        chunkCounter.set(0)
        sessionClosed.set(false)

        requestStream = GRPCInferenceServiceGrpc.newStub(ch)
            .modelStreamInfer(object : StreamObserver<ModelStreamInferResponse> {
                override fun onNext(r: ModelStreamInferResponse) {
                    if (sessionId == thisSessionId) handleResponse(r)
                    else Log.v(TAG, "Discarded stale response for session $thisSessionId")
                }
                override fun onError(t: Throwable) {
                    val status    = Status.fromThrowable(t)
                    val retryable = status.code == Status.Code.UNAVAILABLE ||
                                    status.code == Status.Code.DEADLINE_EXCEEDED
                    Log.e(TAG, "Stream error: ${status.code} — ${status.description}")
                    sessionClosed.set(true)
                    if (retryable && active.get()) {
                        Log.i(TAG, "Retryable error — reconnecting channel in 1.5s")
                        scope.launch(Dispatchers.Main) {
                            delay(1500)
                            if (active.get()) openChannel()
                        }
                    } else {
                        scope.launch(Dispatchers.Main) {
                            onError?.invoke("${status.code}: ${status.description ?: t.message}", retryable)
                        }
                    }
                }
                override fun onCompleted() {
                    Log.d(TAG, "Stream completed")
                    sessionClosed.set(true)
                }
            })
        Log.d(TAG, "New session: $thisSessionId lang=$langId")
    }

    private fun handleResponse(response: ModelStreamInferResponse) {
        if (response.errorMessage.isNotEmpty()) {
            Log.e(TAG, "Inference error: ${response.errorMessage}")
            scope.launch(Dispatchers.Main) { onError?.invoke(response.errorMessage, false) }
            return
        }

        val outputs    = response.inferResponse.outputsList.associateBy { it.name }
        val transcript = extractTranscript(response.inferResponse, outputs) ?: return
        val isFinal    = extractBool(response.inferResponse, outputs, "SESSION_CLOSED")

        if (isFinal) sessionClosed.set(true)

        if (transcript.isNotBlank()) {
            val latencyMs = System.currentTimeMillis() - lastChunkSentMs.get()
            Log.i(TAG, "Transcript: \"$transcript\" | isFinal=$isFinal | latency=${latencyMs}ms")
            scope.launch(Dispatchers.Main) { onTranscript?.invoke(transcript, isFinal) }
        }
    }

    private fun extractTranscript(
        resp: ModelInferResponse,
        outputs: Map<String, ModelInferResponse.InferOutputTensor>
    ): String? {
        val typed = outputs["PARTIAL_TRANSCRIPT"]
            ?.contents?.bytesContentsList?.firstOrNull()?.toStringUtf8()?.trim()
        if (!typed.isNullOrBlank()) return typed

        val rawList = resp.rawOutputContentsList
        val idx = resp.outputsList.indexOfFirst { it.name == "PARTIAL_TRANSCRIPT" }
        if (rawList.isEmpty() || idx < 0 || idx >= rawList.size) return null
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
        if (rawList.isEmpty() || idx < 0 || idx >= rawList.size) return false
        return rawList[idx].byteAt(0) != 0.toByte()
    }

    /** Triton BYTES raw format: 4-byte LE uint32 length + string bytes. */
    private fun decodeBytesRaw(raw: ByteArray): String {
        if (raw.size < 4) return ""
        val len = (raw[0].toInt() and 0xFF) or
                  ((raw[1].toInt() and 0xFF) shl 8) or
                  ((raw[2].toInt() and 0xFF) shl 16) or
                  ((raw[3].toInt() and 0xFF) shl 24)
        if (len <= 0 || 4 + len > raw.size) return ""
        return String(raw, 4, len, Charsets.UTF_8)
    }

    internal companion object {
        const val FLUSH_SAMPLES = 512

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
