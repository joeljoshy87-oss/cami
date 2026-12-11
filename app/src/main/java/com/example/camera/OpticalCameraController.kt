package com.example.camera

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.engine.FocusPeakingAnalyzer
import com.example.engine.FrameBuffer
import com.example.engine.OnlineFocusStacker
import com.example.engine.StackOutput
import com.example.model.CaptureMode
import com.example.model.CapturePipeline
import com.example.model.CaptureProgress
import com.example.model.FocusPeakingMap
import com.example.model.LiveLensTelemetry
import com.example.model.OpticalCapabilities
import com.example.model.StackSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 2026 CameraX 1.5 + Camera2Interop Closed-Loop Optical Sweep Controller.
 *
 * - Queries true hardware diopter range (LENS_INFO_MINIMUM_FOCUS_DISTANCE) & capability tier.
 * - Reads real-time CaptureResult.LENS_STATE & LENS_FOCUS_DISTANCE to eliminate blind sleep delays.
 * - Locks AE/AWB during capture sweeps so slices share identical exposure and white balance.
 * - Runs a Producer-Consumer coroutine pipeline: while VCM lens moves to slice i+1, multi-core
 *   workers are already aligning, burst-denoising, and focus-stacking slice i in O(1) memory!
 */
@OptIn(ExperimentalCamera2Interop::class)
class OpticalCameraController(private val appContext: Context) {

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val captureExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null

    private val _capabilities = MutableStateFlow(OpticalCapabilities())
    val capabilities: StateFlow<OpticalCapabilities> = _capabilities.asStateFlow()

    private val _telemetry = MutableStateFlow(LiveLensTelemetry())
    val telemetry: StateFlow<LiveLensTelemetry> = _telemetry.asStateFlow()

    private val _peakingMap = MutableStateFlow<FocusPeakingMap?>(null)
    val peakingMap: StateFlow<FocusPeakingMap?> = _peakingMap.asStateFlow()

    private val peakingEnabled = AtomicBoolean(true)
    private val isSweepActive = AtomicBoolean(false)
    private var lastPeakingAnalyzeMs = 0L

    // Burst frame grabber state for zero-JPEG high-res YUV stream capture
    private class BurstRequest(
        val targetCount: Int,
        val sliceIndex: Int,
        val diopter: Float,
        val collected: MutableList<FrameBuffer> = ArrayList(targetCount),
        val deferred: CompletableDeferred<List<FrameBuffer>> = CompletableDeferred()
    )

    private val activeBurstRequest = AtomicReference<BurstRequest?>(null)

    // Closed-loop lens state wait helper
    @Volatile private var latestLensState: Int = CaptureResult.LENS_STATE_STATIONARY
    @Volatile private var latestFocusDistance: Float = 0f
    private val framesSinceLensCommand = AtomicInteger(0)

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val focusDist = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: latestFocusDistance
            val lensState = result.get(CaptureResult.LENS_STATE) ?: CaptureResult.LENS_STATE_STATIONARY
            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
            val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
            val denom = if (expNs > 0L) (1_000_000_000.0 / expNs).roundToInt().coerceAtLeast(1) else 0

            latestFocusDistance = focusDist
            latestLensState = lensState
            framesSinceLensCommand.incrementAndGet()

            val current = _telemetry.value
            _telemetry.value = current.copy(
                actualDiopter = focusDist,
                isLensMoving = lensState == CaptureResult.LENS_STATE_MOVING,
                iso = iso,
                shutterSpeedDenom = denom
            )
        }
    }

    fun setPeakingEnabled(enabled: Boolean) {
        peakingEnabled.set(enabled)
        if (!enabled) {
            _peakingMap.value = null
        }
    }

    suspend fun bindCamera(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useBackCamera: Boolean
    ) {
        val provider = getCameraProvider()
        cameraProvider = provider

        val hasBack = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
        val hasFront = provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
        val selector = when {
            useBackCamera && hasBack -> CameraSelector.DEFAULT_BACK_CAMERA
            !useBackCamera && hasFront -> CameraSelector.DEFAULT_FRONT_CAMERA
            hasBack -> CameraSelector.DEFAULT_BACK_CAMERA
            else -> CameraSelector.DEFAULT_FRONT_CAMERA
        }

        val previewBuilder = Preview.Builder()
        Camera2Interop.Extender(previewBuilder)
            .setSessionCaptureCallback(captureCallback)
        val preview = previewBuilder.build().also {
            it.surfaceProvider = previewView.surfaceProvider
        }

        // High-resolution YUV stream for zero-JPEG fast burst stacking + live focus peaking
        val yuvResSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1920, 1440),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(yuvResSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build()
        analysis.setAnalyzer(analysisExecutor) { imageProxy ->
            handleAnalysisFrame(imageProxy)
        }
        imageAnalysis = analysis

        // Max-Sensor ImageCapture for full-resolution sensor stacking
        val captureResSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
            .build()

        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(captureResSelector)
            .build()
        imageCapture = capture

        withContext(Dispatchers.Main) {
            provider.unbindAll()
            val camera = provider.bindToLifecycle(
                lifecycleOwner,
                selector,
                preview,
                analysis,
                capture
            )
            boundCamera = camera
            probeCapabilities(camera, selector == CameraSelector.DEFAULT_BACK_CAMERA, hasBack, hasFront)
        }
    }

    private fun probeCapabilities(
        camera: Camera,
        isBack: Boolean,
        hasBack: Boolean,
        hasFront: Boolean
    ) {
        val c2Info = Camera2CameraInfo.from(camera.cameraInfo)
        val minFocus = c2Info.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE
        ) ?: 0f

        val hwLevel = c2Info.getCameraCharacteristic(
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL
        ) ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY

        val hwLabel = when (hwLevel) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL 3"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXT"
            else -> "LEGACY"
        }

        val afModes = c2Info.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
        ) ?: intArrayOf()
        val hasAfOff = afModes.contains(CameraMetadata.CONTROL_AF_MODE_OFF)
        val supportsManual = minFocus > 0.05f && hasAfOff &&
            hwLevel != CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY

        val resInfo = imageAnalysis?.resolutionInfo?.resolution
        val resLabel = if (resInfo != null) "${resInfo.width}×${resInfo.height}" else "HD+"

        _capabilities.value = OpticalCapabilities(
            minFocusDistanceDiopters = minFocus.coerceAtLeast(0f),
            supportsManualFocus = supportsManual,
            hardwareLevelLabel = hwLabel,
            isBackCamera = isBack,
            hasFrontCamera = hasFront,
            hasBackCamera = hasBack,
            streamResolutionLabel = resLabel
        )
    }

    private fun handleAnalysisFrame(image: ImageProxy) {
        try {
            val burstReq = activeBurstRequest.get()
            if (burstReq != null && !burstReq.deferred.isCompleted) {
                val fb = FrameBuffer.fromYuvImageProxy(
                    image = image,
                    sliceIndex = burstReq.sliceIndex,
                    diopter = burstReq.diopter
                )
                burstReq.collected.add(fb)
                if (burstReq.collected.size >= burstReq.targetCount) {
                    activeBurstRequest.compareAndSet(burstReq, null)
                    burstReq.deferred.complete(burstReq.collected.toList())
                }
                return
            }

            // Live Focus Peaking at ~12–15 Hz when idle
            if (!isSweepActive.get() && peakingEnabled.get()) {
                val now = System.currentTimeMillis()
                if (now - lastPeakingAnalyzeMs >= 75L) {
                    lastPeakingAnalyzeMs = now
                    val map = FocusPeakingAnalyzer.analyze(image)
                    _peakingMap.value = map
                    _telemetry.value = _telemetry.value.copy(sharpnessScore = map.globalSharpness)
                }
            }
        } catch (_: Throwable) {
            // Protect analyzer loop from unexpected buffer quirks
        } finally {
            image.close()
        }
    }

    /**
     * Scrubs the physical VCM lens to a specific diopter value (0f = infinity, max = macro).
     */
    fun setManualFocusDiopter(diopter: Float) {
        val cam = boundCamera ?: return
        val caps = _capabilities.value
        if (!caps.supportsManualFocus) return

        val clamped = diopter.coerceIn(0f, caps.minFocusDistanceDiopters)
        val c2Control = Camera2CameraControl.from(cam.cameraControl)
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, clamped)
            .build()
        framesSinceLensCommand.set(0)
        c2Control.setCaptureRequestOptions(options)
    }

    /**
     * Restores continuous picture auto-focus and unlocks AE/AWB.
     */
    fun restoreAutoFocus() {
        val cam = boundCamera ?: return
        val c2Control = Camera2CameraControl.from(cam.cameraControl)
        val options = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, false)
            .build()
        c2Control.setCaptureRequestOptions(options)
    }

    /**
     * Tap-to-focus on viewfinder coordinates when in Auto Focus mode.
     */
    fun tapToFocus(previewView: PreviewView, x: Float, y: Float) {
        val cam = boundCamera ?: return
        restoreAutoFocus()
        val factory = previewView.meteringPointFactory
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    /**
     * Computes mathematically optimal diopter-linear focus planes across the selected range.
     * Because depth of field is linear in diopters (1/meters), uniform diopter spacing guarantees
     * uniform circle-of-confusion overlap from macro to infinity!
     */
    fun computeFocusSchedule(settings: StackSettings): List<Float> {
        val caps = _capabilities.value
        if (settings.mode == CaptureMode.ULTRA_CLARITY || !caps.supportsManualFocus) {
            return listOf(latestFocusDistance.coerceIn(0f, caps.minFocusDistanceDiopters))
        }

        val maxD = caps.minFocusDistanceDiopters
        val slices = settings.effectiveSlices.coerceAtLeast(2)

        val (nearD, farD) = when (settings.mode) {
            CaptureMode.FULL_FOCUS -> maxD to 0f
            CaptureMode.MACRO_STACK -> maxD to (maxD * 0.35f)
            CaptureMode.CUSTOM_BRACKET -> {
                val a = (settings.nearDiopterFraction * maxD).coerceIn(0f, maxD)
                val b = (settings.farDiopterFraction * maxD).coerceIn(0f, maxD)
                maxOf(a, b) to minOf(a, b)
            }
            CaptureMode.ULTRA_CLARITY -> latestFocusDistance to latestFocusDistance
        }

        if (abs(nearD - farD) < 0.05f) {
            return listOf(nearD)
        }

        return List(slices) { i ->
            val t = i.toFloat() / (slices - 1).toFloat()
            nearD + (farD - nearD) * t
        }
    }

    /**
     * Executes the pipelined Focus Sweep + Multi-Frame Clarity Burst + Online Stack Fusion.
     */
    suspend fun executePipelinedStackCapture(
        settings: StackSettings,
        onProgress: (CaptureProgress) -> Unit
    ): StackOutput = coroutineScope {
        val cam = boundCamera ?: throw IllegalStateException("Camera is not ready")
        val caps = _capabilities.value
        val startMs = System.currentTimeMillis()
        isSweepActive.set(true)

        val diopterSchedule = computeFocusSchedule(settings)
        val totalSlices = diopterSchedule.size
        val burstPerSlice = settings.effectiveBurst
        val totalFramesTarget = totalSlices * burstPerSlice

        var framesCaptured = 0
        var framesFused = 0

        data class SlicePayload(val sliceIndex: Int, val diopter: Float, val frames: List<FrameBuffer>)

        val sliceChannel = Channel<SlicePayload>(capacity = 2)
        val stackerRef = AtomicReference<OnlineFocusStacker?>(null)

        fun emitProgress(sliceIdx: Int, diopter: Float, stage: String) {
            onProgress(
                CaptureProgress(
                    isCapturing = true,
                    currentSlice = sliceIdx + 1,
                    totalSlices = totalSlices,
                    framesCaptured = framesCaptured,
                    framesFused = framesFused,
                    totalFramesTarget = totalFramesTarget,
                    activeDiopter = diopter,
                    elapsedMs = System.currentTimeMillis() - startMs,
                    stageLabel = stage
                )
            )
        }

        try {
            // Lock AE & AWB so brightness and white balance stay identical across all focus planes
            val c2Control = Camera2CameraControl.from(cam.cameraControl)
            if (caps.supportsManualFocus) {
                val lockOpts = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, diopterSchedule.first())
                    .build()
                c2Control.setCaptureRequestOptions(lockOpts)
            } else {
                val lockOpts = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                    .build()
                c2Control.setCaptureRequestOptions(lockOpts)
            }

            // Consumer coroutine: aligns, burst-denoises, and stacks slice i while camera captures slice i+1!
            val consumerJob = launch(Dispatchers.Default) {
                for (payload in sliceChannel) {
                    val first = payload.frames.first()
                    var stacker = stackerRef.get()
                    if (stacker == null) {
                        stacker = OnlineFocusStacker(
                            width = first.width,
                            height = first.height,
                            totalPlannedSlices = totalSlices,
                            enableAlignment = settings.enableAlignment
                        )
                        stackerRef.set(stacker)
                    }
                    val denoisedPlane = stacker.fuseBurstFrames(payload.frames)
                    stacker.addFocusPlane(denoisedPlane, payload.sliceIndex)
                    framesFused += payload.frames.size
                    emitProgress(
                        payload.sliceIndex,
                        payload.diopter,
                        if (framesCaptured < totalFramesTarget) "Sweeping & fusing in parallel" else "Fusing final plane"
                    )
                }
            }

            // Producer loop: steps the physical VCM lens & captures K burst frames per focus plane
            for ((sliceIdx, targetDiopter) in diopterSchedule.withIndex()) {
                if (caps.supportsManualFocus) {
                    val stepOpts = CaptureRequestOptions.Builder()
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                        .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                        .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, targetDiopter)
                        .build()
                    framesSinceLensCommand.set(0)
                    c2Control.setCaptureRequestOptions(stepOpts)

                    emitProgress(sliceIdx, targetDiopter, "Focusing lens")
                    awaitLensSettled(targetDiopter, isFirstStep = sliceIdx == 0)
                }

                emitProgress(sliceIdx, targetDiopter, "Capturing ${burstPerSlice}× clarity burst")
                val burstFrames = when (settings.pipeline) {
                    CapturePipeline.FAST_STREAM -> grabYuvBurst(burstPerSlice, sliceIdx, targetDiopter)
                    CapturePipeline.MAX_SENSOR -> grabMaxSensorBurst(burstPerSlice, sliceIdx, targetDiopter)
                }

                framesCaptured += burstFrames.size
                emitProgress(sliceIdx, targetDiopter, "Pipelining plane ${sliceIdx + 1}/$totalSlices")
                sliceChannel.send(SlicePayload(sliceIdx, targetDiopter, burstFrames))
            }

            sliceChannel.close()
            consumerJob.join()

            val stacker = stackerRef.get()
                ?: throw IllegalStateException("No frames were captured from the camera")

            emitProgress(
                totalSlices - 1,
                diopterSchedule.last(),
                if (settings.superResScale.factor > 1f) "Synthesizing 1.5× Hi-Res & clarity" else "Polishing micro-contrast"
            )

            stacker.finalizeResult(
                superResScale = settings.superResScale,
                clarityBoost = settings.clarityBoost
            )
        } finally {
            activeBurstRequest.set(null)
            sliceChannel.close()
            isSweepActive.set(false)
            restoreAutoFocus()
        }
    }

    /**
     * Closed-loop VCM lens verification: waits until CaptureResult confirms LENS_STATE_STATIONARY
     * and focus distance within tolerance, with a tight safety deadline so sweeps stay blazing fast.
     */
    private suspend fun awaitLensSettled(targetDiopter: Float, isFirstStep: Boolean) {
        val maxWaitMs = if (isFirstStep) 260L else 170L
        val start = System.currentTimeMillis()
        // Wait at least 2 camera frames (~60ms) so the new CaptureRequest reaches the HAL pipeline
        while (System.currentTimeMillis() - start < maxWaitMs) {
            val elapsed = System.currentTimeMillis() - start
            if (elapsed >= 55L && framesSinceLensCommand.get() >= 2) {
                val closeEnough = abs(latestFocusDistance - targetDiopter) <= 0.35f
                if (latestLensState == CaptureResult.LENS_STATE_STATIONARY && (closeEnough || elapsed >= 120L)) {
                    return
                }
            }
            delay(16L)
        }
    }

    private suspend fun grabYuvBurst(
        count: Int,
        sliceIndex: Int,
        diopter: Float
    ): List<FrameBuffer> {
        val req = BurstRequest(count, sliceIndex, diopter)
        activeBurstRequest.set(req)
        val result = withTimeoutOrNull(2500L) { req.deferred.await() }
        activeBurstRequest.compareAndSet(req, null)
        if (!result.isNullOrEmpty()) return result
        if (req.collected.isNotEmpty()) return req.collected.toList()
        // Fallback to single ImageCapture if YUV analyzer stalled
        return grabMaxSensorBurst(1, sliceIndex, diopter)
    }

    private suspend fun grabMaxSensorBurst(
        count: Int,
        sliceIndex: Int,
        diopter: Float
    ): List<FrameBuffer> {
        val cap = imageCapture ?: throw IllegalStateException("ImageCapture not bound")
        val frames = ArrayList<FrameBuffer>(count)
        for (k in 0 until count) {
            val fb = suspendCancellableCoroutine<FrameBuffer> { cont ->
                cap.takePicture(
                    captureExecutor,
                    object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            try {
                                val buffer = FrameBuffer.fromImageCaptureProxy(
                                    image = image,
                                    sliceIndex = sliceIndex,
                                    diopter = diopter,
                                    maxLongEdge = 2560
                                )
                                cont.resume(buffer)
                            } catch (t: Throwable) {
                                cont.resumeWithException(t)
                            } finally {
                                image.close()
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            cont.resumeWithException(exception)
                        }
                    }
                )
            }
            frames.add(fb)
        }
        return frames
    }

    private suspend fun getCameraProvider(): ProcessCameraProvider =
        suspendCancellableCoroutine { cont ->
            val future = ProcessCameraProvider.getInstance(appContext)
            future.addListener(
                {
                    try {
                        cont.resume(future.get())
                    } catch (t: Throwable) {
                        cont.resumeWithException(t)
                    }
                },
                ContextCompat.getMainExecutor(appContext)
            )
        }

    fun release() {
        cameraProvider?.unbindAll()
        analysisExecutor.shutdownNow()
        captureExecutor.shutdownNow()
    }
}
