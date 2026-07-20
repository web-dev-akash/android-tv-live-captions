package com.sonytv.captions.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AudioStreamProcessorTest {

    private val emittedEvents = mutableListOf<StreamEvent>()
    private var fakeSpeechProb = 0f
    private lateinit var processor: AudioStreamProcessor

    private val fakeVad = object : SileroVadDetector {
        override fun speechProbability(frame: FloatArray) = fakeSpeechProb
        override fun reset() {}
        override fun close() {}
    }

    @Before
    fun setUp() {
        emittedEvents.clear()
        fakeSpeechProb = 0f
        processor = AudioStreamProcessor(fakeVad) { emittedEvents.add(it) }
    }

    @Test
    fun silence_chunks_produce_no_events() {
        fakeSpeechProb = 0.0f
        repeat(10) { processor.processPcmChunk(silenceChunk()) }
        assertTrue(emittedEvents.isEmpty())
    }

    @Test
    fun sustained_speech_emits_SpeechChunk_after_onset() {
        fakeSpeechProb = 1.0f
        // Each 400ms chunk has 12 complete VAD frames; onset threshold = 3 consecutive speech frames
        // So first chunk should trigger onset and emit SpeechChunk
        processor.processPcmChunk(silenceChunk())
        val speechEvents = emittedEvents.filterIsInstance<StreamEvent.SpeechChunk>()
        assertTrue("Expected SpeechChunk after onset, got ${emittedEvents.size} events", speechEvents.isNotEmpty())
    }

    @Test
    fun silence_after_speech_emits_UtteranceEnd_after_hangover() {
        // Establish speaking state
        fakeSpeechProb = 1.0f
        repeat(3) { processor.processPcmChunk(silenceChunk()) }
        emittedEvents.clear()

        // Switch to silence — hangover = 9 frames (288ms); each chunk = 12 frames → one chunk triggers end
        fakeSpeechProb = 0.0f
        processor.processPcmChunk(silenceChunk())

        assertTrue(
            "Expected UtteranceEnd in ${emittedEvents.map { it::class.simpleName }}",
            emittedEvents.any { it is StreamEvent.UtteranceEnd }
        )
    }

    @Test
    fun reset_returns_processor_to_silence_state() {
        fakeSpeechProb = 1.0f
        repeat(3) { processor.processPcmChunk(silenceChunk()) }
        processor.reset()
        emittedEvents.clear()

        fakeSpeechProb = 0.0f
        processor.processPcmChunk(silenceChunk())
        assertTrue("After reset, silence should produce no events", emittedEvents.isEmpty())
    }

    // 400ms of PCM16 mono at 16kHz = 16000 * 0.4 * 2 = 12800 bytes
    private fun silenceChunk() = ByteArray(12800)
}
