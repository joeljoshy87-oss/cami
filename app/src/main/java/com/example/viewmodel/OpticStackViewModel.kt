package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.camera.view.PreviewView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.camera.OpticalCameraController
import com.example.data.StackRepository
import com.example.engine.OnlineFocusStacker
import com.example.model.AppScreen
import com.example.model.CaptureMode
import com.example.model.CapturePipeline
import com.example.model.CaptureProgress
import com.example.model.FocusPeakingMap
import com.example.model.LiveLensTelemetry
import com.example.model.OpticalCapabilities
import com.example.model.StackRecord
import com.example.model.StackSettings
import com.example.model.SuperResScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OpticStackViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = StackRepository(application.applicationContext)
    val cameraController = OpticalCameraController(application.applicationContext)

    val settings: StateFlow<StackSettings> = repository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = StackSettings()
    )

    val capabilities: StateFlow<OpticalCapabilities> = cameraController.capabilities
    val telemetry: StateFlow<LiveLensTelemetry> = cameraController.telemetry
    val peakingMap: StateFlow<FocusPeakingMap?> = cameraController.peakingMap

    private val _captureProgress = MutableStateFlow(CaptureProgress())
    val captureProgress: StateFlow<CaptureProgress> = _captureProgress.asStateFlow()

    private val _records = MutableStateFlow<List<StackRecord>>(emptyList())
    val records: StateFlow<List<StackRecord>> = _records.asStateFlow()

    private val _currentScreen = MutableStateFlow<AppScreen>(AppScreen.Camera)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _useBackCamera = MutableStateFlow(true)
    val useBackCamera: StateFlow<Boolean> = _useBackCamera.asStateFlow()

    private val _manualFocusPreviewActive = MutableStateFlow(false)
    val manualFocusPreviewActive: StateFlow<Boolean> = _manualFocusPreviewActive.asStateFlow()

    private val _manualFocusFraction = MutableStateFlow(0.5f)
    val manualFocusFraction: StateFlow<Float> = _manualFocusFraction.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private var activeCaptureJob: Job? = null

    init {
        viewModelScope.launch {
            _records.value = repository.loadAllRecords()
        }
        viewModelScope.launch {
            settings.collect { s ->
                cameraController.setPeakingEnabled(s.focusPeakingEnabled)
            }
        }
    }

    fun bindCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        viewModelScope.launch {
            runCatching {
                cameraController.bindCamera(lifecycleOwner, previewView, _useBackCamera.value)
            }.onFailure { err ->
                _statusBanner.value = "Camera init failed: ${err.localizedMessage ?: "Unavailable"}"
            }
        }
    }

    fun switchCamera() {
        if (_captureProgress.value.isCapturing) return
        _useBackCamera.value = !_useBackCamera.value
        _manualFocusPreviewActive.value = false
    }

    fun scrubManualFocus(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        _manualFocusFraction.value = clamped
        _manualFocusPreviewActive.value = true
        val maxD = capabilities.value.minFocusDistanceDiopters
        if (maxD > 0f) {
            cameraController.setManualFocusDiopter(clamped * maxD)
        }
    }

    fun resetToAutoFocus() {
        _manualFocusPreviewActive.value = false
        cameraController.restoreAutoFocus()
    }

    fun markNearBracket() {
        val frac = _manualFocusFraction.value
        updateSettings { it.copy(mode = CaptureMode.CUSTOM_BRACKET, nearDiopterFraction = frac) }
    }

    fun markFarBracket() {
        val frac = _manualFocusFraction.value
        updateSettings { it.copy(mode = CaptureMode.CUSTOM_BRACKET, farDiopterFraction = frac) }
    }

    fun resetFullFocusRange() {
        updateSettings {
            it.copy(
                mode = CaptureMode.FULL_FOCUS,
                nearDiopterFraction = 1.0f,
                farDiopterFraction = 0.0f
            )
        }
        resetToAutoFocus()
    }

    fun setCaptureMode(mode: CaptureMode) {
        updateSettings { it.copy(mode = mode) }
    }

    fun setPipeline(pipeline: CapturePipeline) {
        updateSettings { it.copy(pipeline = pipeline) }
    }

    fun setFocusSlices(slices: Int) {
        updateSettings { it.copy(focusSlices = slices.coerceIn(2, 24)) }
    }

    fun setClarityBurst(burst: Int) {
        updateSettings { it.copy(clarityBurstPerSlice = burst.coerceIn(1, 12)) }
    }

    fun setSuperResScale(scale: SuperResScale) {
        updateSettings { it.copy(superResScale = scale) }
    }

    fun setAlignmentEnabled(enabled: Boolean) {
        updateSettings { it.copy(enableAlignment = enabled) }
    }

    fun setClarityBoost(boost: Float) {
        updateSettings { it.copy(clarityBoost = boost.coerceIn(0f, 1f)) }
    }

    fun toggleFocusPeaking() {
        updateSettings { it.copy(focusPeakingEnabled = !it.focusPeakingEnabled) }
    }

    private fun updateSettings(transform: (StackSettings) -> StackSettings) {
        val updated = transform(settings.value)
        viewModelScope.launch {
            repository.saveSettings(updated)
        }
    }

    fun startOrCancelCapture() {
        if (_captureProgress.value.isCapturing) {
            activeCaptureJob?.cancel()
            activeCaptureJob = null
            _captureProgress.value = CaptureProgress()
            _statusBanner.value = "Capture cancelled"
            return
        }

        val currentSettings = settings.value
        val startMs = System.currentTimeMillis()
        _statusBanner.value = null

        activeCaptureJob = viewModelScope.launch {
            try {
                val output = cameraController.executePipelinedStackCapture(
                    settings = currentSettings,
                    onProgress = { progress ->
                        _captureProgress.value = progress
                    }
                )
                val totalTimeMs = System.currentTimeMillis() - startMs
                val record = repository.saveStackResult(
                    output = output,
                    burstPerSlice = currentSettings.effectiveBurst,
                    processingTimeMs = totalTimeMs,
                    modeLabel = currentSettings.mode.label,
                    pipelineLabel = currentSettings.pipeline.label
                )
                output.stackedBitmap.recycle()
                output.referenceBitmap.recycle()
                output.depthMapBitmap.recycle()

                _records.value = listOf(record) + _records.value
                _captureProgress.value = CaptureProgress()
                _currentScreen.value = AppScreen.Inspector(record.id)
            } catch (_: CancellationException) {
                _captureProgress.value = CaptureProgress()
            } catch (t: Throwable) {
                _captureProgress.value = CaptureProgress()
                _statusBanner.value = "Stack failed: ${t.localizedMessage ?: "Unknown error"}"
            } finally {
                activeCaptureJob = null
            }
        }
    }

    /**
     * Imports user-selected burst/focus-bracket photos via Android's zero-permission Photo Picker
     * and runs the exact same high-speed OnlineFocusStacker on them!
     */
    fun stackImportedPhotos(uris: List<Uri>) {
        if (uris.size < 2) {
            _statusBanner.value = "Select at least 2 photos to focus-stack or boost clarity"
            return
        }
        if (_captureProgress.value.isCapturing) return

        val currentSettings = settings.value
        val startMs = System.currentTimeMillis()
        activeCaptureJob = viewModelScope.launch {
            try {
                _captureProgress.value = CaptureProgress(
                    isCapturing = true,
                    isImporting = true,
                    totalSlices = uris.size,
                    totalFramesTarget = uris.size,
                    stageLabel = "Decoding imported photos"
                )

                var stacker: OnlineFocusStacker? = null
                var decodedCount = 0

                withContext(Dispatchers.Default) {
                    uris.forEachIndexed { idx, uri ->
                        val fb = repository.decodeUriToFrameBuffer(uri, sliceIndex = idx, maxLongEdge = 2048)
                        if (fb != null) {
                            if (stacker == null) {
                                stacker = OnlineFocusStacker(
                                    width = fb.width,
                                    height = fb.height,
                                    totalPlannedSlices = uris.size,
                                    enableAlignment = currentSettings.enableAlignment
                                )
                            }
                            val s = stacker!!
                            if (fb.width == s.width && fb.height == s.height) {
                                s.addFocusPlane(fb, idx)
                                decodedCount++
                            }
                        }
                        _captureProgress.value = CaptureProgress(
                            isCapturing = true,
                            isImporting = true,
                            currentSlice = idx + 1,
                            totalSlices = uris.size,
                            framesCaptured = idx + 1,
                            framesFused = decodedCount,
                            totalFramesTarget = uris.size,
                            elapsedMs = System.currentTimeMillis() - startMs,
                            stageLabel = "Fusing photo ${idx + 1}/${uris.size}"
                        )
                    }
                }

                val finalStacker = stacker ?: throw IllegalStateException("Could not decode selected photos")
                val output = finalStacker.finalizeResult(
                    superResScale = currentSettings.superResScale,
                    clarityBoost = currentSettings.clarityBoost
                )
                val elapsed = System.currentTimeMillis() - startMs
                val record = repository.saveStackResult(
                    output = output,
                    burstPerSlice = 1,
                    processingTimeMs = elapsed,
                    modeLabel = "Photo Import",
                    pipelineLabel = "Multi-Scale"
                )
                output.stackedBitmap.recycle()
                output.referenceBitmap.recycle()
                output.depthMapBitmap.recycle()

                _records.value = listOf(record) + _records.value
                _captureProgress.value = CaptureProgress()
                _currentScreen.value = AppScreen.Inspector(record.id)
            } catch (_: CancellationException) {
                _captureProgress.value = CaptureProgress()
            } catch (t: Throwable) {
                _captureProgress.value = CaptureProgress()
                _statusBanner.value = "Import stack failed: ${t.localizedMessage ?: "Error"}"
            } finally {
                activeCaptureJob = null
            }
        }
    }

    fun openGallery() {
        _currentScreen.value = AppScreen.Gallery
    }

    fun openInspector(recordId: String) {
        _currentScreen.value = AppScreen.Inspector(recordId)
    }

    fun navigateBack() {
        _currentScreen.value = when (_currentScreen.value) {
            is AppScreen.Inspector -> AppScreen.Camera
            AppScreen.Gallery -> AppScreen.Camera
            AppScreen.Camera -> AppScreen.Camera
        }
    }

    fun deleteRecord(record: StackRecord) {
        viewModelScope.launch {
            repository.deleteRecord(record)
            _records.value = _records.value.filterNot { it.id == record.id }
            val screen = _currentScreen.value
            if (screen is AppScreen.Inspector && screen.recordId == record.id) {
                _currentScreen.value = AppScreen.Gallery
            }
        }
    }

    fun getShareUri(record: StackRecord): Uri = repository.getShareableUri(record)

    fun dismissBanner() {
        _statusBanner.value = null
    }

    override fun onCleared() {
        super.onCleared()
        cameraController.release()
    }
}
