package com.example.engine

import android.graphics.Bitmap
import com.example.model.SuperResScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class StackOutput(
    val stackedBitmap: Bitmap,
    val referenceBitmap: Bitmap,
    val depthMapBitmap: Bitmap,
    val width: Int,
    val height: Int,
    val slicesProcessed: Int,
    val totalFramesFused: Int,
    val estimatedSnrGainDb: Float
)

/**
 * 2026 Constant-Memory ($O(1)$ RAM) Parallel Multi-Core Computational Photography Engine.
 *
 * Pipeline per focus slice:
 *  1. Handheld alignment + HDR+-inspired Robust Edge-Preserving Burst Denoising
 *     (crushes poor-camera luma & chroma sensor noise by sqrt(K) without motion ghosting).
 *  2. Multi-scale Sum of Modified Laplacian (SML) energy on the *denoised* luma plane
 *     so real optical sharpness wins instead of sensor grain.
 *  3. O(1) separable 2-pass sliding-window Gaussian smoothing of focus energy maps
 *     to eliminate halo rings and pixel confetti.
 *  4. Online numerically-stable power-weighted Soft-Winner accumulation (zero OOM!).
 *  5. Optional 1.5x Catmull-Rom Super-Res detail synthesis + edge-aware micro-contrast polish.
 */
class OnlineFocusStacker(
    val width: Int,
    val height: Int,
    private val totalPlannedSlices: Int,
    private val enableAlignment: Boolean = true
) {
    private val pixelCount = width * height
    private val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)

    // Online O(1)-memory accumulators
    private val accR = FloatArray(pixelCount)
    private val accG = FloatArray(pixelCount)
    private val accB = FloatArray(pixelCount)
    private val accW = FloatArray(pixelCount)
    private val maxEnergy = FloatArray(pixelCount) { -1f }
    private val bestSlice = ShortArray(pixelCount)

    // Reusable scratch buffers to keep GC pressure minimal
    private val rawEnergy = FloatArray(pixelCount)
    private val tempBlur = FloatArray(pixelCount)
    private val smoothEnergy = FloatArray(pixelCount)

    private var globalRefLuma: ByteArray? = null
    private var referenceArgbSnapshot: IntArray? = null

    var slicesProcessed: Int = 0
        private set

    var totalFramesFused: Int = 0
        private set

    /**
     * Step 1: Fuses K burst frames captured at the same focal plane into one clean, low-noise frame.
     * Uses adaptive Cauchy/Tukey shrinkage on luminance difference so moving edges don't ghost,
     * while static regions and noisy chroma channels get full multi-frame SNR boost.
     */
    suspend fun fuseBurstFrames(burst: List<FrameBuffer>): FrameBuffer = coroutineScope {
        require(burst.isNotEmpty()) { "Burst list must not be empty" }
        val ref = burst.first()
        if (referenceArgbSnapshot == null) {
            // Save a single unstacked raw reference frame for the Before/After Inspector
            referenceArgbSnapshot = ref.argb.copyOf()
        }
        if (burst.size == 1) {
            totalFramesFused += 1
            return@coroutineScope ref
        }

        // Align all burst frames to burst[0] in parallel
        val shifts = burst.mapIndexed { idx, frame ->
            async(Dispatchers.Default) {
                if (idx == 0 || !enableAlignment || frame.width != width || frame.height != height) {
                    AlignmentShift(0, 0)
                } else {
                    FrameAligner.estimateShift(ref.luma, frame.luma, width, height, maxSearchPx = 18)
                }
            }
        }.awaitAll()

        val outArgb = IntArray(pixelCount)
        val outLuma = ByteArray(pixelCount)

        // Adaptive noise rejection threshold: generous enough to merge budget-sensor grain (~18..26 luma levels),
        // steep 4th-power falloff rejects real scene motion cleanly.
        val invTau = 1f / 26f
        val invChromaTau = 1f / 42f

        parallelRows { yStart, yEnd ->
            val refArgb = ref.argb
            val refLuma = ref.luma
            val frameCount = burst.size

            for (y in yStart until yEnd) {
                val rowOff = y * width
                for (x in 0 until width) {
                    val idx = rowOff + x
                    val c0 = refArgb[idx]
                    val r0 = (c0 shr 16) and 0xFF
                    val g0 = (c0 shr 8) and 0xFF
                    val b0 = c0 and 0xFF
                    val y0 = refLuma[idx].toInt() and 0xFF

                    var sumY = y0.toFloat()
                    var sumWY = 1f
                    var sumR = r0.toFloat()
                    var sumG = g0.toFloat()
                    var sumB = b0.toFloat()
                    var sumWC = 1f

                    for (k in 1 until frameCount) {
                        val f = burst[k]
                        if (f.width != width || f.height != height) continue
                        val sh = shifts[k]
                        val tx = x + sh.dx
                        val ty = y + sh.dy
                        if (tx !in 0 until width || ty !in 0 until height) continue

                        val tIdx = ty * width + tx
                        val yk = f.luma[tIdx].toInt() and 0xFF
                        val diffY = abs(yk - y0).toFloat()

                        // Edge-preserving robust luma weight
                        val ratioY = diffY * invTau
                        val r2 = ratioY * ratioY
                        val wy = 1f / (1f + r2 * r2)

                        // Stronger chroma-noise averaging for poor-quality camera sensors
                        val ratioC = diffY * invChromaTau
                        val c2 = ratioC * ratioC
                        val wc = 1f / (1f + c2 * c2)

                        val ck = f.argb[tIdx]
                        sumY += yk * wy
                        sumWY += wy

                        sumR += ((ck shr 16) and 0xFF) * wc
                        sumG += ((ck shr 8) and 0xFF) * wc
                        sumB += (ck and 0xFF) * wc
                        sumWC += wc
                    }

                    val fusedY = (sumY / sumWY).toInt().coerceIn(0, 255)
                    var fr = (sumR / sumWC).toInt()
                    var fg = (sumG / sumWC).toInt()
                    var fb = (sumB / sumWC).toInt()

                    // Re-inject crisp fused luma into denoised RGB to keep color clean and edges sharp
                    val rgbLuma = (77 * fr + 150 * fg + 29 * fb) shr 8
                    val delta = fusedY - rgbLuma
                    fr = (fr + delta).coerceIn(0, 255)
                    fg = (fg + delta).coerceIn(0, 255)
                    fb = (fb + delta).coerceIn(0, 255)

                    outArgb[idx] = (0xFF shl 24) or (fr shl 16) or (fg shl 8) or fb
                    outLuma[idx] = fusedY.toByte()
                }
            }
        }

        totalFramesFused += burst.size
        FrameBuffer(width, height, outArgb, outLuma, ref.sliceIndex, ref.diopter)
    }

    /**
     * Step 2: Streams one denoised focus plane into the online multi-scale focus accumulator.
     */
    suspend fun addFocusPlane(frame: FrameBuffer, sliceIndex: Int) = coroutineScope {
        if (frame.width != width || frame.height != height) return@coroutineScope

        if (referenceArgbSnapshot == null) {
            referenceArgbSnapshot = frame.argb.copyOf()
        }

        // Align slice to global reference to compensate hand tremor between focus steps
        val shift = if (globalRefLuma == null) {
            globalRefLuma = frame.luma.copyOf()
            AlignmentShift(0, 0)
        } else if (enableAlignment) {
            FrameAligner.estimateShift(globalRefLuma!!, frame.luma, width, height, maxSearchPx = 22)
        } else {
            AlignmentShift(0, 0)
        }

        val argb = frame.argb
        val luma = frame.luma

        // 2a. Multi-scale Sum of Modified Laplacian (stride 1 fine texture + stride 2 broad edges)
        parallelRows { yStart, yEnd ->
            val yLo = max(2, yStart)
            val yHi = min(height - 2, yEnd)
            for (y in yLo until yHi) {
                val r0 = y * width
                val rM1 = (y - 1) * width
                val rP1 = (y + 1) * width
                val rM2 = (y - 2) * width
                val rP2 = (y + 2) * width
                for (x in 2 until width - 2) {
                    val idx = r0 + x
                    val c = luma[idx].toInt() and 0xFF
                    // Fine scale (1px)
                    val l1x = abs(2 * c - (luma[idx - 1].toInt() and 0xFF) - (luma[idx + 1].toInt() and 0xFF))
                    val l1y = abs(2 * c - (luma[rM1 + x].toInt() and 0xFF) - (luma[rP1 + x].toInt() and 0xFF))
                    // Medium scale (2px)
                    val l2x = abs(2 * c - (luma[idx - 2].toInt() and 0xFF) - (luma[idx + 2].toInt() and 0xFF))
                    val l2y = abs(2 * c - (luma[rM2 + x].toInt() and 0xFF) - (luma[rP2 + x].toInt() and 0xFF))

                    // Combined multi-scale sharpness energy with tiny floor
                    rawEnergy[idx] = (l1x + l1y) * 0.65f + (l2x + l2y) * 0.35f + 0.5f
                }
            }
        }

        // 2b. Fast O(1) separable 2-pass quasi-Gaussian smoothing of the sharpness energy map
        val blurRadius = (min(width, height) / 110).coerceIn(4, 14)
        separableBoxBlur(rawEnergy, tempBlur, smoothEnergy, blurRadius)
        separableBoxBlur(smoothEnergy, tempBlur, smoothEnergy, blurRadius)

        // 2c. Online numerically-stable Soft-Winner power-weighted fusion
        // Power p = 4.0 gives sharp focus selection while blending transitions seamlessly with zero halos.
        val sIdxShort = sliceIndex.toShort()
        parallelRows { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val dstRow = y * width
                val sy = (y + shift.dy).coerceIn(0, height - 1)
                val srcRow = sy * width
                for (x in 0 until width) {
                    val dstIdx = dstRow + x
                    val sx = (x + shift.dx).coerceIn(0, width - 1)
                    val srcIdx = srcRow + sx

                    val e = smoothEnergy[srcIdx]
                    val c = argb[srcIdx]
                    val r = ((c shr 16) and 0xFF).toFloat()
                    val g = ((c shr 8) and 0xFF).toFloat()
                    val b = (c and 0xFF).toFloat()

                    val prevMax = maxEnergy[dstIdx]
                    if (prevMax < 0f) {
                        maxEnergy[dstIdx] = e
                        accR[dstIdx] = r
                        accG[dstIdx] = g
                        accB[dstIdx] = b
                        accW[dstIdx] = 1f
                        bestSlice[dstIdx] = sIdxShort
                    } else if (e > prevMax) {
                        // Renormalize existing accumulator by (prevMax / e)^4 so floats never overflow
                        val ratio = prevMax / e
                        val r2 = ratio * ratio
                        val rescale = r2 * r2
                        accR[dstIdx] = accR[dstIdx] * rescale + r
                        accG[dstIdx] = accG[dstIdx] * rescale + g
                        accB[dstIdx] = accB[dstIdx] * rescale + b
                        accW[dstIdx] = accW[dstIdx] * rescale + 1f
                        maxEnergy[dstIdx] = e
                        bestSlice[dstIdx] = sIdxShort
                    } else {
                        val ratio = e / prevMax
                        val r2 = ratio * ratio
                        val w = r2 * r2
                        if (w > 0.01f) {
                            accR[dstIdx] += r * w
                            accG[dstIdx] += g * w
                            accB[dstIdx] += b * w
                            accW[dstIdx] += w
                        }
                    }
                }
            }
        }

        slicesProcessed += 1
    }

    internal suspend fun finalizeRawPixels(clarityBoost: Float): IntArray = coroutineScope {
        val basePixels = IntArray(pixelCount)
        parallelRows { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val rowOff = y * width
                for (x in 0 until width) {
                    val i = rowOff + x
                    val w = accW[i]
                    if (w > 0f) {
                        val inv = 1f / w
                        val r = (accR[i] * inv + 0.5f).toInt().coerceIn(0, 255)
                        val g = (accG[i] * inv + 0.5f).toInt().coerceIn(0, 255)
                        val b = (accB[i] * inv + 0.5f).toInt().coerceIn(0, 255)
                        basePixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
        }

        if (clarityBoost > 0.02f) {
            applyEdgeAwareClarity(basePixels, width, height, clarityBoost.coerceIn(0f, 1f))
        } else {
            basePixels
        }
    }

    /**
     * Step 3: Finalizes the online accumulator, optionally runs 1.5x Super-Res synthesis,
     * applies edge-aware micro-contrast polish, and renders the Focus Depth Map.
     */
    suspend fun finalizeResult(
        superResScale: SuperResScale,
        clarityBoost: Float
    ): StackOutput = coroutineScope {
        val enhancedPixels = finalizeRawPixels(clarityBoost)

        // Optional 1.5x Super-Resolution bicubic detail synthesis
        val finalBitmap: Bitmap
        val finalW: Int
        val finalH: Int
        if (superResScale == SuperResScale.SUPER_1_5X) {
            finalW = (width * 1.5f).toInt()
            finalH = (height * 1.5f).toInt()
            val srPixels = superResUpscaleCatmullRom(enhancedPixels, width, height, finalW, finalH)
            finalBitmap = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
            finalBitmap.setPixels(srPixels, 0, finalW, 0, 0, finalW, finalH)
        } else {
            finalW = width
            finalH = height
            finalBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            finalBitmap.setPixels(enhancedPixels, 0, width, 0, 0, width, height)
        }

        val refPixels = referenceArgbSnapshot ?: enhancedPixels
        val refBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(refPixels, 0, width, 0, 0, width, height)
        }

        val depthBitmap = renderDepthMapBitmap()

        val avgBurst = if (slicesProcessed > 0) totalFramesFused.toFloat() / slicesProcessed.toFloat() else 1f
        val snrGainDb = if (avgBurst <= 1f) 0f else (10.0 * log10(avgBurst.toDouble())).toFloat()

        StackOutput(
            stackedBitmap = finalBitmap,
            referenceBitmap = refBitmap,
            depthMapBitmap = depthBitmap,
            width = finalW,
            height = finalH,
            slicesProcessed = slicesProcessed,
            totalFramesFused = totalFramesFused,
            estimatedSnrGainDb = snrGainDb
        )
    }

    private suspend fun separableBoxBlur(
        src: FloatArray,
        tmp: FloatArray,
        dst: FloatArray,
        radius: Int
    ) = coroutineScope {
        val window = (radius * 2 + 1).toFloat()
        val invWindow = 1f / window

        // Horizontal pass (parallel over rows)
        parallelRows { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val row = y * width
                var sum = 0f
                for (dx in -radius..radius) {
                    sum += src[row + dx.coerceIn(0, width - 1)]
                }
                for (x in 0 until width) {
                    tmp[row + x] = sum * invWindow
                    val removeIdx = (x - radius).coerceIn(0, width - 1)
                    val addIdx = (x + radius + 1).coerceIn(0, width - 1)
                    sum += src[row + addIdx] - src[row + removeIdx]
                }
            }
        }

        // Vertical pass (parallel over column strips)
        val colChunks = workerCount
        val colChunkSize = (width + colChunks - 1) / colChunks
        (0 until colChunks).map { c ->
            val xStart = c * colChunkSize
            val xEnd = min(width, xStart + colChunkSize)
            async(Dispatchers.Default) {
                for (x in xStart until xEnd) {
                    var sum = 0f
                    for (dy in -radius..radius) {
                        sum += tmp[dy.coerceIn(0, height - 1) * width + x]
                    }
                    for (y in 0 until height) {
                        dst[y * width + x] = sum * invWindow
                        val removeY = (y - radius).coerceIn(0, height - 1)
                        val addY = (y + radius + 1).coerceIn(0, height - 1)
                        sum += tmp[addY * width + x] - tmp[removeY * width + x]
                    }
                }
            }
        }.awaitAll()
    }

    /**
     * Edge-aware unsharp mask & micro-contrast restoration for cheap phone lenses.
     * Applies adaptive threshold so flat sky/shadow regions stay clean while real edges pop.
     */
    private suspend fun applyEdgeAwareClarity(
        src: IntArray,
        w: Int,
        h: Int,
        strength: Float
    ): IntArray = coroutineScope {
        val out = IntArray(w * h)
        val amount = strength * 0.95f
        val noiseCoring = 6f // Ignore tiny residual noise deltas below 6/255

        parallelRows { yStart, yEnd ->
            for (y in yStart until yEnd) {
                val row = y * w
                val yPrev = max(0, y - 1) * w
                val yNext = min(h - 1, y + 1) * w
                for (x in 0 until w) {
                    val idx = row + x
                    val c = src[idx]
                    if (x == 0 || x == w - 1 || y == 0 || y == h - 1) {
                        out[idx] = c
                        continue
                    }

                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF

                    val cL = src[idx - 1]
                    val cR = src[idx + 1]
                    val cU = src[yPrev + x]
                    val cD = src[yNext + x]

                    val blurR = (r * 4 + ((cL shr 16) and 0xFF) + ((cR shr 16) and 0xFF) + ((cU shr 16) and 0xFF) + ((cD shr 16) and 0xFF)) * 0.125f
                    val blurG = (g * 4 + ((cL shr 8) and 0xFF) + ((cR shr 8) and 0xFF) + ((cU shr 8) and 0xFF) + ((cD shr 8) and 0xFF)) * 0.125f
                    val blurB = (b * 4 + (cL and 0xFF) + (cR and 0xFF) + (cU and 0xFF) + (cD and 0xFF)) * 0.125f

                    val dR = r - blurR
                    val dG = g - blurG
                    val dB = b - blurB
                    val lumaDelta = abs(0.3f * dR + 0.59f * dG + 0.11f * dB)

                    if (lumaDelta <= noiseCoring) {
                        out[idx] = c
                    } else {
                        val edgeGain = ((lumaDelta - noiseCoring) / (lumaDelta + 4f)).coerceIn(0f, 1f) * amount
                        val nr = (r + dR * edgeGain).toInt().coerceIn(0, 255)
                        val ng = (g + dG * edgeGain).toInt().coerceIn(0, 255)
                        val nb = (b + dB * edgeGain).toInt().coerceIn(0, 255)
                        out[idx] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
            }
        }
        out
    }

    /**
     * Multi-core Catmull-Rom Bicubic Super-Resolution synthesis.
     */
    private suspend fun superResUpscaleCatmullRom(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int
    ): IntArray = coroutineScope {
        val out = IntArray(dstW * dstH)
        val scaleX = srcW.toFloat() / dstW.toFloat()
        val scaleY = srcH.toFloat() / dstH.toFloat()

        val chunkSize = (dstH + workerCount - 1) / workerCount
        (0 until workerCount).map { wIdx ->
            val yStart = wIdx * chunkSize
            val yEnd = min(dstH, yStart + chunkSize)
            async(Dispatchers.Default) {
                for (y in yStart until yEnd) {
                    val fy = (y + 0.5f) * scaleY - 0.5f
                    val iy = kotlin.math.floor(fy).toInt()
                    val ty = fy - iy
                    val wy0 = cubicWeight(-1f - ty)
                    val wy1 = cubicWeight(-ty)
                    val wy2 = cubicWeight(1f - ty)
                    val wy3 = cubicWeight(2f - ty)

                    val sy0 = (iy - 1).coerceIn(0, srcH - 1) * srcW
                    val sy1 = iy.coerceIn(0, srcH - 1) * srcW
                    val sy2 = (iy + 1).coerceIn(0, srcH - 1) * srcW
                    val sy3 = (iy + 2).coerceIn(0, srcH - 1) * srcW
                    val dstRow = y * dstW

                    for (x in 0 until dstW) {
                        val fx = (x + 0.5f) * scaleX - 0.5f
                        val ix = kotlin.math.floor(fx).toInt()
                        val tx = fx - ix
                        val wx0 = cubicWeight(-1f - tx)
                        val wx1 = cubicWeight(-tx)
                        val wx2 = cubicWeight(1f - tx)
                        val wx3 = cubicWeight(2f - tx)

                        val sx0 = (ix - 1).coerceIn(0, srcW - 1)
                        val sx1 = ix.coerceIn(0, srcW - 1)
                        val sx2 = (ix + 1).coerceIn(0, srcW - 1)
                        val sx3 = (ix + 2).coerceIn(0, srcW - 1)

                        var r = 0f
                        var g = 0f
                        var b = 0f

                        // Unrolled 4x4 bicubic tap accumulation
                        val rows = intArrayOf(sy0, sy1, sy2, sy3)
                        val wys = floatArrayOf(wy0, wy1, wy2, wy3)
                        for (j in 0..3) {
                            val rowBase = rows[j]
                            val wy = wys[j]
                            val c0 = src[rowBase + sx0]
                            val c1 = src[rowBase + sx1]
                            val c2 = src[rowBase + sx2]
                            val c3 = src[rowBase + sx3]

                            val rr = ((c0 shr 16) and 0xFF) * wx0 + ((c1 shr 16) and 0xFF) * wx1 +
                                ((c2 shr 16) and 0xFF) * wx2 + ((c3 shr 16) and 0xFF) * wx3
                            val gg = ((c0 shr 8) and 0xFF) * wx0 + ((c1 shr 8) and 0xFF) * wx1 +
                                ((c2 shr 8) and 0xFF) * wx2 + ((c3 shr 8) and 0xFF) * wx3
                            val bb = (c0 and 0xFF) * wx0 + (c1 and 0xFF) * wx1 +
                                (c2 and 0xFF) * wx2 + (c3 and 0xFF) * wx3

                            r += rr * wy
                            g += gg * wy
                            b += bb * wy
                        }

                        out[dstRow + x] = (0xFF shl 24) or
                            (r.toInt().coerceIn(0, 255) shl 16) or
                            (g.toInt().coerceIn(0, 255) shl 8) or
                            b.toInt().coerceIn(0, 255)
                    }
                }
            }
        }.awaitAll()
        out
    }

    private fun cubicWeight(x: Float): Float {
        val ax = abs(x)
        return when {
            ax <= 1f -> (1.5f * ax - 2.5f) * ax * ax + 1f
            ax < 2f -> ((-0.5f * ax + 2.5f) * ax - 4f) * ax + 2f
            else -> 0f
        }
    }

    /**
     * Generates a sleek optical Focus Depth Map (Near = Warm Amber -> Mid = Emerald -> Far = Laser Cyan -> Obsidian).
     */
    private fun renderDepthMapBitmap(): Bitmap {
        val scale = max(1, max(width, height) / 720)
        val dw = max(1, width / scale)
        val dh = max(1, height / scale)
        val pixels = IntArray(dw * dh)
        val denom = max(1, max(slicesProcessed, totalPlannedSlices) - 1).toFloat()

        for (y in 0 until dh) {
            val sy = min(height - 1, y * scale)
            val srcRow = sy * width
            val dstRow = y * dw
            for (x in 0 until dw) {
                val sx = min(width - 1, x * scale)
                val t = (bestSlice[srcRow + sx].toFloat() / denom).coerceIn(0f, 1f)
                pixels[dstRow + x] = depthColorRamp(t)
            }
        }

        return Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, dw, 0, 0, dw, dh)
        }
    }

    private fun depthColorRamp(t: Float): Int {
        // 0.0 (Near Macro) = Optical Amber (#FFB300)
        // 0.45 (Mid) = Emerald (#00E676)
        // 0.8 (Far) = Laser Cyan (#00E5FF)
        // 1.0 (Infinity) = Deep Indigo-Blue (#2962FF)
        val r: Int
        val g: Int
        val b: Int
        when {
            t < 0.45f -> {
                val f = t / 0.45f
                r = (255 * (1f - f)).toInt()
                g = (179 + (230 - 179) * f).toInt()
                b = (118 * f).toInt()
            }
            t < 0.8f -> {
                val f = (t - 0.45f) / 0.35f
                r = 0
                g = (230 + (229 - 230) * f).toInt()
                b = (118 + (255 - 118) * f).toInt()
            }
            else -> {
                val f = (t - 0.8f) / 0.2f
                r = (41 * f).toInt()
                g = (229 * (1f - f) + 98 * f).toInt()
                b = 255
            }
        }
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }

    private suspend fun parallelRows(block: (yStart: Int, yEnd: Int) -> Unit) = coroutineScope {
        val chunkSize = (height + workerCount - 1) / workerCount
        (0 until workerCount).map { w ->
            val yStart = w * chunkSize
            val yEnd = min(height, yStart + chunkSize)
            async(Dispatchers.Default) {
                if (yStart < yEnd) block(yStart, yEnd)
            }
        }.awaitAll()
    }
}
