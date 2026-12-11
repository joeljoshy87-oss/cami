package com.example.engine

import androidx.camera.core.ImageProxy
import com.example.model.FocusPeakingMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Ultra-fast (<2ms) live Focus Peaking analyzer operating directly on the Y-plane
 * of CameraX ImageAnalysis frames. Produces a compact rotated edge-energy grid
 * for real-time cyan focus peaking visualization on the viewfinder.
 */
object FocusPeakingAnalyzer {

    private const val TARGET_GRID_LONG_EDGE = 96

    fun analyze(image: ImageProxy): FocusPeakingMap {
        val srcW = image.width
        val srcH = image.height
        val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360

        val yPlane = image.planes[0]
        val buf = yPlane.buffer.duplicate().apply { rewind() }
        val rowStride = yPlane.rowStride
        val pixStride = yPlane.pixelStride
        val bytes = ByteArray(buf.remaining())
        buf.get(bytes)

        val step = max(2, max(srcW, srcH) / TARGET_GRID_LONG_EDGE)
        val gridSrcW = max(4, srcW / step)
        val gridSrcH = max(4, srcH / step)

        val smallLuma = IntArray(gridSrcW * gridSrcH)
        for (gy in 0 until gridSrcH) {
            val sy = min(srcH - 1, gy * step)
            val rowOff = sy * rowStride
            val dstRow = gy * gridSrcW
            for (gx in 0 until gridSrcW) {
                val sx = min(srcW - 1, gx * step)
                val idx = rowOff + sx * pixStride
                smallLuma[dstRow + gx] = if (idx < bytes.size) bytes[idx].toInt() and 0xFF else 0
            }
        }

        val outW = if (rotation == 90 || rotation == 270) gridSrcH else gridSrcW
        val outH = if (rotation == 90 || rotation == 270) gridSrcW else gridSrcH
        val edges = FloatArray(outW * outH)

        var sumSharp = 0.0
        var count = 0

        for (y in 1 until gridSrcH - 1) {
            val row = y * gridSrcW
            val prevRow = (y - 1) * gridSrcW
            val nextRow = (y + 1) * gridSrcW
            for (x in 1 until gridSrcW - 1) {
                val c = smallLuma[row + x]
                // Modified Laplacian on downsampled luma
                val lx = abs(2 * c - smallLuma[row + x - 1] - smallLuma[row + x + 1])
                val ly = abs(2 * c - smallLuma[prevRow + x] - smallLuma[nextRow + x])
                val energy = (lx + ly).toFloat()

                // Threshold tuned for crisp peaking without background noise flicker
                val normalized = ((energy - 22f) / 64f).coerceIn(0f, 1f)
                sumSharp += energy
                count++

                val outIdx = when (rotation) {
                    90 -> x * outW + (outW - 1 - y)
                    180 -> (outH - 1 - y) * outW + (outW - 1 - x)
                    270 -> (outH - 1 - x) * outW + y
                    else -> y * outW + x
                }
                edges[outIdx] = normalized
            }
        }

        val globalSharpness = if (count > 0) ((sumSharp / count) / 30.0).toFloat().coerceIn(0f, 1f) else 0f
        return FocusPeakingMap(
            width = outW,
            height = outH,
            edgeStrengths = edges,
            globalSharpness = globalSharpness
        )
    }
}
