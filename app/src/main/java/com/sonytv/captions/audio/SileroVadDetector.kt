package com.sonytv.captions.audio

import kotlin.math.sqrt

interface SileroVadDetector {
    fun speechProbability(frame: FloatArray): Float
    fun reset()
    fun close()

    companion object {
        const val FRAME_SAMPLES    = 512
        const val SPEECH_THRESHOLD = 0.5f
    }
}

class EnergyVadDetector : SileroVadDetector {

    private companion object {
        // RMS threshold in normalized float32 PCM (÷32768). Speech typically 0.01–0.1, silence <0.003.
        const val ENERGY_THRESHOLD = 0.025f
    }

    override fun speechProbability(frame: FloatArray): Float {
        val rms = sqrt(frame.sumOf { (it * it).toDouble() } / frame.size).toFloat()
        return if (rms >= ENERGY_THRESHOLD) 1.0f else 0.0f
    }

    override fun reset() {}
    override fun close() {}
}
