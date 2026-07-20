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
        private const val SPEECH_ONSET_FRAMES  = 1
        private const val HANGOVER_FRAMES      = 12   // ~384ms — survives word gaps without over-buffering
        private const val MIN_UTTERANCE_FRAMES = 6
        private const val MAX_UTTERANCE_MS     = 8_000L
    }

    private enum class State { SILENCE, SPEAKING }

    private var state            = State.SILENCE
    private var speechOnsetCount = 0
    private var silenceHangover  = 0
    private var utteranceFrames  = 0
    private var utteranceStartMs = 0L
    private var frameCarry       = FloatArray(0)

    fun processPcmChunk(pcmBytes: ByteArray) {
        val newFloats = pcm16ToFloat32(pcmBytes)
        val all       = frameCarry + newFloats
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
                        state            = State.SPEAKING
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
        frameCarry       = FloatArray(0)
        vad.reset()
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
