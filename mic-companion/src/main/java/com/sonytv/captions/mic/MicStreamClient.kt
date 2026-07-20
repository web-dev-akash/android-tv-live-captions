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

private const val TAG         = "MicStreamClient"
private const val SAMPLE_RATE = 16000
private const val CHUNK_BYTES = 12800   // 400ms at 16kHz mono 16bit — must match TV app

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
