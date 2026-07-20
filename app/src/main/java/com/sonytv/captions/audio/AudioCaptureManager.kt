package com.sonytv.captions.audio

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "AudioCaptureManager"

data class AudioInputDevice(
    val id: Int,
    val name: String,
    val type: Int,
    val isDefault: Boolean = false
)

sealed class CaptureState {
    object Idle : CaptureState()
    object Recording : CaptureState()
    data class Error(val message: String) : CaptureState()
}

class AudioCaptureManager(private val context: Context) {

    companion object {
        const val SAMPLE_RATE = 16000
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val CHUNK_SIZE_MS = 200
        val BYTES_PER_SAMPLE = 2                          // PCM_16BIT = 2 bytes per sample
        val CHUNK_SAMPLES = (SAMPLE_RATE * CHUNK_SIZE_MS) / 1000
        val CHUNK_BYTES = CHUNK_SAMPLES * BYTES_PER_SAMPLE  // mono output chunk size
        private const val SCO_WAIT_MS = 3000L
        // TYPE_BLE_HEADSET = 26, added in Android 12 but present on some TVs via BLE audio
        const val TYPE_BLE_HEADSET = 26
    }

    private val _captureState = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val captureState: StateFlow<CaptureState> = _captureState

    private val _availableDevices = MutableStateFlow<List<AudioInputDevice>>(emptyList())
    val availableDevices: StateFlow<List<AudioInputDevice>> = _availableDevices

    private val _selectedDevice = MutableStateFlow<AudioInputDevice?>(null)
    val selectedDevice: StateFlow<AudioInputDevice?> = _selectedDevice

    private var audioRecord: AudioRecord? = null
    private var recordingJob: Job? = null
    private var onChunkReady: ((ByteArray) -> Unit)? = null
    private var scoReady = false

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val scoReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)
            scoReady = state == AudioManager.SCO_AUDIO_STATE_CONNECTED
            Log.d(TAG, "SCO state changed: $state — ready=$scoReady")
            if (scoReady) refreshDevices()
        }
    }

    init {
        context.registerReceiver(
            scoReceiver,
            IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_CHANGED)
        )
    }

    fun refreshDevices() {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val ranked = devices
            .filter { it.type != AudioDeviceInfo.TYPE_TELEPHONY }
            .map { device ->
                AudioInputDevice(
                    id = device.id,
                    name = device.productName.toString().ifBlank { deviceTypeName(device.type) },
                    type = device.type
                )
            }
            .sortedBy { devicePriority(it.type) }

        _availableDevices.value = ranked
        Log.d(TAG, "Available input devices: ${ranked.map { "${it.name}(${it.type})" }}")

        if (_selectedDevice.value == null || ranked.none { it.id == _selectedDevice.value?.id }) {
            _selectedDevice.value = ranked.firstOrNull()
        }
    }

    fun selectDevice(device: AudioInputDevice) {
        Log.d(TAG, "User selected device: ${device.name}")
        _selectedDevice.value = device
    }

    fun startCapture(scope: CoroutineScope, onChunkReady: (ByteArray) -> Unit) {
        if (!hasPermission()) {
            _captureState.value = CaptureState.Error("RECORD_AUDIO permission not granted")
            return
        }
        if (_captureState.value is CaptureState.Recording) {
            Log.w(TAG, "startCapture called while already recording – ignoring")
            return
        }

        this.onChunkReady = onChunkReady
        recordingJob = scope.launch(Dispatchers.IO) {
            activateBluetoothScoIfNeeded()
            runCaptureLoop()
        }
    }

    fun stopCapture() {
        recordingJob?.cancel()
        recordingJob = null
        releaseAudioRecord()
        stopBluetoothSco()
        _captureState.value = CaptureState.Idle
        Log.d(TAG, "Capture stopped")
    }

    fun release() {
        stopCapture()
        try { context.unregisterReceiver(scoReceiver) } catch (_: Exception) {}
    }

    // ---- Internal -----------------------------------------------------------

    private suspend fun activateBluetoothScoIfNeeded() {
        val btConnected = audioManager.isBluetoothA2dpOn || audioManager.isBluetoothScoOn ||
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == TYPE_BLE_HEADSET }

        if (!btConnected) return

        Log.d(TAG, "Bluetooth detected — setting MODE_IN_COMMUNICATION and starting SCO")

        // MODE_IN_COMMUNICATION is required on Android 11 for SCO to be accepted
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.startBluetoothSco()
        audioManager.isBluetoothScoOn = true

        val deadline = System.currentTimeMillis() + SCO_WAIT_MS
        while (!scoReady && System.currentTimeMillis() < deadline && currentCoroutineContext().isActive) {
            delay(200)
        }

        if (scoReady) {
            Log.d(TAG, "SCO connected — refreshing devices")
            refreshDevices()
        } else {
            Log.w(TAG, "SCO did not connect within ${SCO_WAIT_MS}ms — falling back")
            stopBluetoothSco()
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun stopBluetoothSco() {
        try {
            audioManager.stopBluetoothSco()
            audioManager.isBluetoothScoOn = false
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping SCO: ${e.message}")
        }
    }

    private suspend fun runCaptureLoop() {
        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AUDIO_FORMAT)
        val bufferSize = maxOf(minBufferSize * 2, CHUNK_BYTES * 2)

        val record = buildAudioRecord(bufferSize) ?: run {
            _captureState.value = CaptureState.Error("Failed to initialise AudioRecord")
            return
        }

        audioRecord = record

        try {
            record.startRecording()
            _captureState.value = CaptureState.Recording
            Log.d(TAG, "Recording started — device: ${_selectedDevice.value?.name ?: "default"} type=${_selectedDevice.value?.type}")

            val buffer = ByteArray(if (captureIsStereo) CHUNK_BYTES * 2 else CHUNK_BYTES)
            var accumulated = ByteArray(0)
            var totalBytesRead = 0
            var zeroReadCount = 0

            while (currentCoroutineContext().isActive) {
                val read = record.read(buffer, 0, buffer.size)
                when {
                    read > 0 -> {
                        totalBytesRead += read
                        zeroReadCount = 0
                        val pcm = if (captureIsStereo) stereoToMono(buffer.copyOf(read)) else buffer.copyOf(read)
                        accumulated += pcm
                        while (accumulated.size >= CHUNK_BYTES) {
                            val chunk = accumulated.copyOf(CHUNK_BYTES)
                            accumulated = accumulated.copyOfRange(CHUNK_BYTES, accumulated.size)
                            onChunkReady?.invoke(chunk)
                        }
                    }
                    read == 0 -> {
                        zeroReadCount++
                        if (zeroReadCount % 50 == 1) {
                            Log.w(TAG, "AudioRecord returning 0 bytes (count=$zeroReadCount, total read so far=$totalBytesRead)")
                        }
                    }
                    read == AudioRecord.ERROR_INVALID_OPERATION -> {
                        Log.e(TAG, "AudioRecord: ERROR_INVALID_OPERATION")
                        _captureState.value = CaptureState.Error("AudioRecord invalid operation")
                        break
                    }
                    read == AudioRecord.ERROR_BAD_VALUE -> {
                        Log.e(TAG, "AudioRecord: ERROR_BAD_VALUE")
                        _captureState.value = CaptureState.Error("AudioRecord bad value")
                        break
                    }
                    else -> Log.w(TAG, "AudioRecord.read returned unexpected value: $read")
                }
            }
            Log.d(TAG, "Capture loop ended — total bytes read: $totalBytesRead")
        } finally {
            releaseAudioRecord()
        }
    }

    // Whether the active AudioRecord is capturing stereo (needs down-mix to mono)
    private var captureIsStereo = false

    @Suppress("MissingPermission")
    private fun buildAudioRecord(bufferSize: Int): AudioRecord? {
        val selectedType = _selectedDevice.value?.type
        val audioSource = when {
            scoReady -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
            selectedType == TYPE_BLE_HEADSET -> MediaRecorder.AudioSource.VOICE_RECOGNITION
            else -> MediaRecorder.AudioSource.MIC
        }

        Log.d(TAG, "Building AudioRecord with source=$audioSource scoReady=$scoReady")

        // TV built-in mic is natively STEREO — try stereo first, fall back to mono
        val channelConfigs = listOf(
            AudioFormat.CHANNEL_IN_STEREO to true,
            AudioFormat.CHANNEL_IN_MONO   to false
        )

        for ((channelConfig, isStereo) in channelConfigs) {
            try {
                val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channelConfig, AUDIO_FORMAT)
                val buf = maxOf(minBuf * 2, bufferSize * (if (isStereo) 2 else 1))
                val record = AudioRecord(audioSource, SAMPLE_RATE, channelConfig, AUDIO_FORMAT, buf)

                // Don't override device routing when SCO is active — SCO handles it
                if (!scoReady) {
                    _selectedDevice.value?.let { device ->
                        val deviceInfo = audioManager
                            .getDevices(AudioManager.GET_DEVICES_INPUTS)
                            .firstOrNull { it.id == device.id }
                        if (deviceInfo != null) {
                            record.setPreferredDevice(deviceInfo)
                            Log.d(TAG, "setPreferredDevice(${device.name})")
                        }
                    }
                }

                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    captureIsStereo = isStereo
                    Log.d(TAG, "AudioRecord ready — ${if (isStereo) "STEREO→MONO" else "MONO"}")
                    return record
                }
                record.release()
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord init failed (stereo=$isStereo): ${e.message}")
            }
        }

        Log.e(TAG, "AudioRecord failed to initialise with any channel config")
        return null
    }

    /** Average left+right channels into a single mono channel. */
    private fun stereoToMono(stereo: ByteArray): ByteArray {
        val mono = ByteArray(stereo.size / 2)
        var i = 0
        var o = 0
        while (i < stereo.size - 3) {
            val left  = (stereo[i].toInt() and 0xFF) or (stereo[i + 1].toInt() shl 8)
            val right = (stereo[i + 2].toInt() and 0xFF) or (stereo[i + 3].toInt() shl 8)
            val mixed = ((left.toShort().toInt() + right.toShort().toInt()) / 2).toShort()
            mono[o]     = (mixed.toInt() and 0xFF).toByte()
            mono[o + 1] = (mixed.toInt() shr 8).toByte()
            i += 4
            o += 2
        }
        return mono
    }

    private fun releaseAudioRecord() {
        audioRecord?.let {
            try {
                if (it.recordingState == AudioRecord.RECORDSTATE_RECORDING) it.stop()
                it.release()
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing AudioRecord: ${e.message}")
            }
        }
        audioRecord = null
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED

    private fun devicePriority(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_USB_DEVICE      -> 0  // USB mic — most reliable on Android TV
        AudioDeviceInfo.TYPE_USB_HEADSET     -> 0
        AudioDeviceInfo.TYPE_WIRED_HEADSET   -> 1
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO   -> 2
        AudioDeviceInfo.TYPE_BUILTIN_MIC     -> 3
        TYPE_BLE_HEADSET                     -> 4  // last resort — HAL blocks it on Sony TV
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP  -> 5
        else                                  -> 10
    }

    private fun deviceTypeName(type: Int): String = when (type) {
        TYPE_BLE_HEADSET                     -> "BLE Headset (mic)"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO   -> "Bluetooth Headset (mic)"
        AudioDeviceInfo.TYPE_WIRED_HEADSET   -> "Wired Headset (with mic)"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones (no mic)"
        AudioDeviceInfo.TYPE_BUILTIN_MIC     -> "Built-in Microphone"
        AudioDeviceInfo.TYPE_USB_DEVICE      -> "USB Microphone"
        AudioDeviceInfo.TYPE_USB_HEADSET     -> "USB Headset"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP  -> "Bluetooth A2DP"
        else                                  -> "Unknown Device ($type)"
    }
}
