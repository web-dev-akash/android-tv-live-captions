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

    private lateinit var vad: SileroVadDetectorImpl

    @Before
    fun setUp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        vad = SileroVadDetectorImpl(ctx)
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
        val frame = FloatArray(SileroVadDetector.FRAME_SAMPLES) { i ->
            (0.5f * sin(2.0 * Math.PI * 200.0 * i / 16000.0)).toFloat()
        }
        var maxProb = 0f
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
