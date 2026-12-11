package com.example

import com.example.engine.FrameAligner
import com.example.engine.FrameBuffer
import com.example.engine.OnlineFocusStacker
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class FocusStackEngineTest {

    @Test
    fun burstDenoising_reducesSensorNoiseVarianceSignificantly() = runTest {
        val w = 128
        val h = 128
        val baseVal = 120
        val rng = Random(42)

        // Generate 8 noisy burst frames simulating a poor-quality high-ISO camera sensor
        val burst = List(8) {
            val argb = IntArray(w * h)
            val luma = ByteArray(w * h)
            for (i in 0 until w * h) {
                val n = rng.nextInt(-18, 19)
                val v = (baseVal + n).coerceIn(0, 255)
                argb[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                luma[i] = v.toByte()
            }
            FrameBuffer(w, h, argb, luma)
        }

        val stacker = OnlineFocusStacker(w, h, totalPlannedSlices = 1, enableAlignment = false)
        val fused = stacker.fuseBurstFrames(burst)

        val singleErr = burst.first().luma.map { abs((it.toInt() and 0xFF) - baseVal) }.average()
        val fusedErr = fused.luma.map { abs((it.toInt() and 0xFF) - baseVal) }.average()

        assertTrue(
            "Expected burst fusion MAE ($fusedErr) to be less than half of single noisy frame ($singleErr)",
            fusedErr < singleErr * 0.55
        )
    }

    @Test
    fun focusStacking_selectsSharpRegionFromEachFocalPlane() = runTest {
        val w = 160
        val h = 120

        // Slice 0: Left half has crisp checkerboard (in focus), right half is flat gray (blurred)
        val slice0 = createHalfSharpFrame(w, h, sharpLeft = true, sliceIndex = 0)
        // Slice 1: Left half is flat gray (blurred), right half has crisp checkerboard (in focus)
        val slice1 = createHalfSharpFrame(w, h, sharpLeft = false, sliceIndex = 1)

        val stacker = OnlineFocusStacker(w, h, totalPlannedSlices = 2, enableAlignment = false)
        stacker.addFocusPlane(slice0, 0)
        stacker.addFocusPlane(slice1, 1)

        val pixels = stacker.finalizeRawPixels(clarityBoost = 0f)

        val leftContrast = measureRegionContrast(pixels, w, xStart = 20, xEnd = 60, yStart = 20, yEnd = 100)
        val rightContrast = measureRegionContrast(pixels, w, xStart = 100, xEnd = 140, yStart = 20, yEnd = 100)

        assertTrue("Left region should retain sharp focus contrast ($leftContrast)", leftContrast > 50.0)
        assertTrue("Right region should retain sharp focus contrast ($rightContrast)", rightContrast > 50.0)
        assertEquals(2, stacker.slicesProcessed)
    }

    @Test
    fun frameAligner_detectsSyntheticHandheldShift() {
        val w = 160
        val h = 160
        val ref = ByteArray(w * h)
        val shifted = ByteArray(w * h)
        val trueDx = 6
        val trueDy = -4

        fun pattern(x: Int, y: Int): Int {
            val block = if (((x / 12) + (y / 12)) % 2 == 0) 210 else 45
            val ring = if ((x - 80) * (x - 80) + (y - 80) * (y - 80) < 900) 180 else block
            return ring
        }

        for (y in 0 until h) {
            for (x in 0 until w) {
                ref[y * w + x] = pattern(x, y).toByte()
                val sx = (x - trueDx).coerceIn(0, w - 1)
                val sy = (y - trueDy).coerceIn(0, h - 1)
                shifted[y * w + x] = pattern(sx, sy).toByte()
            }
        }

        val shift = FrameAligner.estimateShift(ref, shifted, w, h, maxSearchPx = 16)
        assertTrue("Expected dx near $trueDx, got ${shift.dx}", abs(shift.dx - trueDx) <= 1)
        assertTrue("Expected dy near $trueDy, got ${shift.dy}", abs(shift.dy - trueDy) <= 1)
    }

    private fun createHalfSharpFrame(w: Int, h: Int, sharpLeft: Boolean, sliceIndex: Int): FrameBuffer {
        val argb = IntArray(w * h)
        val luma = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inSharpHalf = if (sharpLeft) x < w / 2 else x >= w / 2
                val v = if (inSharpHalf) {
                    if (((x / 3) + (y / 3)) % 2 == 0) 230 else 30
                } else {
                    130
                }
                val idx = y * w + x
                argb[idx] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                luma[idx] = v.toByte()
            }
        }
        return FrameBuffer(w, h, argb, luma, sliceIndex = sliceIndex)
    }

    private fun measureRegionContrast(
        pixels: IntArray,
        w: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int
    ): Double {
        var sum = 0.0
        var count = 0
        for (y in yStart until yEnd) {
            val row = y * w
            for (x in xStart until xEnd - 1) {
                val c1 = pixels[row + x] and 0xFF
                val c2 = pixels[row + x + 1] and 0xFF
                sum += abs(c1 - c2)
                count++
            }
        }
        return if (count > 0) sum / count else 0.0
    }
}
