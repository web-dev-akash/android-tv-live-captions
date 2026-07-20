package com.sonytv.captions.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sonytv.captions.audio.AudioCaptureManager
import com.sonytv.captions.audio.AudioInputDevice
import com.sonytv.captions.audio.AudioStreamProcessor
import com.sonytv.captions.audio.CaptureState
import com.sonytv.captions.audio.REMOTE_MIC_DEVICE_ID
import com.sonytv.captions.audio.REMOTE_MIC_DEVICE_TYPE
import com.sonytv.captions.audio.REMOTE_MIC_PORT
import com.sonytv.captions.audio.RemoteMicServer
import com.sonytv.captions.audio.EnergyVadDetector
import com.sonytv.captions.audio.StreamEvent
import com.sonytv.captions.grpc.TritonGrpcClient
import com.sonytv.captions.model.SupportedLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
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

    private val audioDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val audioManager    = AudioCaptureManager(application)
    private val remoteMicServer = RemoteMicServer()
    private val vad             = EnergyVadDetector()

    private val tritonClient = TritonGrpcClient(
        scope        = viewModelScope,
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
        audioDispatcher.close()
    }

    fun startRecording() {
        if (_uiState.value.isRecording) return
        Log.d(TAG, "startRecording()")
        streamProcessor.reset()
        tritonClient.connect(_uiState.value.selectedLanguage.code)
        _uiState.update { it.copy(isRecording = true, statusMessage = "Recording…", errorMessage = null) }
        audioManager.startCapture(viewModelScope) { pcmChunk ->
            viewModelScope.launch(audioDispatcher) { streamProcessor.processPcmChunk(pcmChunk) }
        }
    }

    fun startRemoteCapture() {
        if (_uiState.value.isRecording) return
        Log.d(TAG, "startRemoteCapture()")
        val ip = remoteMicServer.getLocalIpAddress()
        streamProcessor.reset()
        tritonClient.connect(_uiState.value.selectedLanguage.code)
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
            scope               = viewModelScope,
            onPhoneConnected    = { _uiState.update { it.copy(phoneConnected = true, statusMessage = "Recording…") } },
            onPhoneDisconnected = { _uiState.update { it.copy(phoneConnected = false, statusMessage = "Phone disconnected — reconnect to resume") } },
            onChunkReady        = { pcmChunk ->
                viewModelScope.launch(audioDispatcher) { streamProcessor.processPcmChunk(pcmChunk) }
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
                selectedDevice   = newSelected
            )
        }
    }

    private fun handleTranscript(text: String, isFinal: Boolean) {
        if (isFinal) {
            _uiState.update { state ->
                val lines = (state.captionLines + text).takeLast(MAX_CAPTION_LINES)
                state.copy(captionLines = lines, currentLine = "", connectionOk = true, errorMessage = null)
            }
        } else if (text != _uiState.value.currentLine) {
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
