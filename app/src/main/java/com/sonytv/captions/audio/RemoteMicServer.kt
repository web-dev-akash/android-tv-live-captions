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
import kotlin.jvm.Volatile

private const val TAG = "RemoteMicServer"
const val REMOTE_MIC_PORT = 9876
const val REMOTE_MIC_DEVICE_TYPE = 999   // sentinel — not a real AudioDeviceInfo type
const val REMOTE_MIC_DEVICE_ID   = -1

class RemoteMicServer {

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var serverJob: Job? = null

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
                serverSocket = ServerSocket(REMOTE_MIC_PORT)
                val ss = serverSocket!!
                Log.d(TAG, "Listening on :$REMOTE_MIC_PORT")
                while (isActive) {
                    val client = ss.accept()
                    Log.d(TAG, "Phone connected: ${client.inetAddress}")
                    onPhoneConnected()
                    try {
                        handleClient(client, onChunkReady)
                    } finally {
                        Log.d(TAG, "Phone disconnected")
                        onPhoneDisconnected()
                    }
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
            val accumulated = java.io.ByteArrayOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                accumulated.write(buffer, 0, read)
                while (accumulated.size() >= AudioCaptureManager.CHUNK_BYTES) {
                    val bytes = accumulated.toByteArray()
                    onChunkReady(bytes.copyOf(AudioCaptureManager.CHUNK_BYTES))
                    accumulated.reset()
                    if (bytes.size > AudioCaptureManager.CHUNK_BYTES) {
                        accumulated.write(bytes, AudioCaptureManager.CHUNK_BYTES, bytes.size - AudioCaptureManager.CHUNK_BYTES)
                    }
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
