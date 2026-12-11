package com.example.model

import kotlin.math.log10
import kotlin.math.sqrt

enum class CaptureMode(val label: String, val shortHint: String) {
    FULL_FOCUS("Full Focus", "Near → ∞ sweep + burst clarity"),
    MACRO_STACK("Macro", "Dense near-field focal slices"),
    ULTRA_CLARITY("Ultra Clarity", "Heavy multi-frame denoise stack"),
    CUSTOM_BRACKET("A–B Bracket", "Sweep custom near & far marks")
}

enum class CapturePipeline(val label: String, val detail: String) {
    FAST_STREAM("Fast Stream", "Zero-JPEG YUV burst (~2–3s)"),
    MAX_SENSOR("Max Sensor", "Full-res ISP frames (slower)")
}

enum class SuperResScale(val factor: Float, val label: String) {
    NATIVE_1X(1.0f, "1.0×"),
    SUPER_1_5X(1.5f, "1.5× Hi-Res")
}

data class StackSettings(
    val mode: CaptureMode = CaptureMode.FULL_FOCUS,
    val pipeline: CapturePipeline = CapturePipeline.FAST_STREAM,
    val focusSlices: Int = 9,
    val clarityBurstPerSlice: Int = 4,
    val superResScale: SuperResScale = SuperResScale.NATIVE_1X,
    val enableAlignment: Boolean = true,
    val clarityBoost: Float = 0.45f,
    val focusPeakingEnabled: Boolean = true,
    val nearDiopterFraction: Float = 1.0f, // 1.0 = closest focus (max diopters)
    val farDiopterFraction: Float = 0.0f   // 0.0 = infinity (0 diopters)
) {
    val effectiveSlices: Int
        get() = when (mode) {
            CaptureMode.ULTRA_CLARITY -> 1
            else -> focusSlices.coerceIn(2, 24)
        }

    val effectiveBurst: Int
        get() = when (mode) {
            CaptureMode.ULTRA_CLARITY -> clarityBurstPerSlice.coerceAtLeast(6)
            else -> clarityBurstPerSlice.coerceIn(1, 12)
        }

    val totalFramesPlanned: Int
        get() = effectiveSlices * effectiveBurst

    /** Theoretical SNR improvement in dB from multi-frame temporal fusion: 10 * log10(K) */
    val estimatedSnrGainDb: Float
        get() = if (effectiveBurst <= 1) 0f else (10.0 * log10(effectiveBurst.toDouble())).toFloat()

    val noiseReductionPercent: Int
        get() = if (effectiveBurst <= 1) 0 else ((1.0 - 1.0 / sqrt(effectiveBurst.toDouble())) * 100.0).toInt()
}

data class OpticalCapabilities(
    val minFocusDistanceDiopters: Float = 0f,
    val supportsManualFocus: Boolean = false,
    val hardwareLevelLabel: String = "PROBING",
    val isBackCamera: Boolean = true,
    val hasFrontCamera: Boolean = true,
    val hasBackCamera: Boolean = true,
    val streamResolutionLabel: String = "HD+"
)

data class LiveLensTelemetry(
    val actualDiopter: Float = 0f,
    val isLensMoving: Boolean = false,
    val iso: Int = 0,
    val shutterSpeedDenom: Int = 0,
    val sharpnessScore: Float = 0f
)

data class FocusPeakingMap(
    val width: Int,
    val height: Int,
    val edgeStrengths: FloatArray,
    val globalSharpness: Float
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FocusPeakingMap) return false
        return width == other.width && height == other.height && globalSharpness == other.globalSharpness
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + globalSharpness.hashCode()
        return result
    }
}

data class CaptureProgress(
    val isCapturing: Boolean = false,
    val isImporting: Boolean = false,
    val currentSlice: Int = 0,
    val totalSlices: Int = 0,
    val framesCaptured: Int = 0,
    val framesFused: Int = 0,
    val totalFramesTarget: Int = 0,
    val activeDiopter: Float = 0f,
    val elapsedMs: Long = 0L,
    val stageLabel: String = ""
) {
    val fraction: Float
        get() = if (totalFramesTarget <= 0) 0f
        else ((framesCaptured * 0.55f + framesFused * 0.45f) / totalFramesTarget.toFloat()).coerceIn(0f, 1f)
}

data class StackRecord(
    val id: String,
    val timestampMs: Long,
    val stackedPath: String,
    val referencePath: String,
    val depthMapPath: String,
    val mediaStoreUri: String?,
    val width: Int,
    val height: Int,
    val slicesCount: Int,
    val burstPerSlice: Int,
    val totalFramesFused: Int,
    val processingTimeMs: Long,
    val estimatedSnrGainDb: Float,
    val modeLabel: String,
    val pipelineLabel: String
)

sealed interface AppScreen {
    data object Camera : AppScreen
    data object Gallery : AppScreen
    data class Inspector(val recordId: String) : AppScreen
}

fun formatDiopterToDistance(diopter: Float): String {
    if (diopter <= 0.08f) return "∞"
    val meters = 1.0f / diopter
    return when {
        meters < 0.995f -> "${(meters * 100f).toInt()} cm"
        meters < 10f -> String.format(java.util.Locale.US, "%.2f m", meters)
        else -> String.format(java.util.Locale.US, "%.0f m", meters)
    }
}
