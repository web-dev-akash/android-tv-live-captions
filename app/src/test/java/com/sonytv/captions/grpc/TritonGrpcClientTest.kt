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
    fun buildRequest_outputs_include_required_tensor_names() {
        val req = TritonGrpcClient.buildRequest(
            samples = FloatArray(512), isFinal = false,
            requestId = "chunk-1", sessionId = "s", langId = "hi"
        )
        val outputNames = req.outputsList.map { it.name }
        assertTrue("PARTIAL_TRANSCRIPT" in outputNames)
        assertTrue("SESSION_CLOSED" in outputNames)
    }
}
