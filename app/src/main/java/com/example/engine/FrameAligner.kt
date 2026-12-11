package com.example.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class AlignmentShift(val dx: Int, val dy: Int)

/**
 * Coarse-to-fine 2D translation registration for stabilizing handheld burst shots
 * and correcting micro-shake across focus slices in a few milliseconds.
 */
object FrameAligner {

    /**
     * Estimates integer pixel shift (dx, dy) such that target(x + dx, y + dy) aligns with ref(x, y).
     */
    fun estimateShift(
        refLuma: ByteArray,
        targetLuma: ByteArray,
        width: Int,
        height: Int,
        maxSearchPx: Int = 20
    ): AlignmentShift {
        if (width < 64 || height < 64) return AlignmentShift(0, 0)

        // Stage 1: 4x downsampled coarse pyramid search
        val ds = 4
        val cw = width / ds
        val ch = height / ds
        val refCoarse = downsample4x(refLuma, width, height, cw, ch)
        val tgtCoarse = downsample4x(targetLuma, width, height, cw, ch)

        val coarseRange = max(1, maxSearchPx / ds)
        val marginX = max(coarseRange + 2, cw / 6)
        val marginY = max(coarseRange + 2, ch / 6)
        val xStart = marginX
        val xEnd = cw - marginX
        val yStart = marginY
        val yEnd = ch - marginY

        if (xEnd <= xStart + 4 || yEnd <= yStart + 4) return AlignmentShift(0, 0)

        var bestCx = 0
        var bestCy = 0
        var bestCoarseSad = Long.MAX_VALUE

        for (dy in -coarseRange..coarseRange) {
            for (dx in -coarseRange..coarseRange) {
                var sad = 0L
                var y = yStart
                while (y < yEnd) {
                    val rRow = y * cw
                    val tRow = (y + dy) * cw
                    var x = xStart
                    while (x < xEnd) {
                        val rv = refCoarse[rRow + x]
                        val tv = tgtCoarse[tRow + x + dx]
                        sad += abs(rv - tv)
                        x += 2
                    }
                    y += 2
                }
                // Slight preference for zero shift on ties to avoid drift in flat scenes
                val tieBias = (abs(dx) + abs(dy)) * 8L
                if (sad + tieBias < bestCoarseSad) {
                    bestCoarseSad = sad + tieBias
                    bestCx = dx
                    bestCy = dy
                }
            }
        }

        // Stage 2: Full-resolution local refinement around coarse estimate (±3px)
        val baseDx = bestCx * ds
        val baseDy = bestCy * ds
        val refineRadius = 3

        val fMarginX = max(maxSearchPx + refineRadius + 4, width / 5)
        val fMarginY = max(maxSearchPx + refineRadius + 4, height / 5)
        val fxStart = fMarginX
        val fxEnd = width - fMarginX
        val fyStart = fMarginY
        val fyEnd = height - fMarginY

        if (fxEnd <= fxStart + 8 || fyEnd <= fyStart + 8) {
            return AlignmentShift(baseDx, baseDy)
        }

        val stride = max(2, min(width, height) / 140)
        var bestDx = baseDx
        var bestDy = baseDy
        var bestFineSad = Long.MAX_VALUE

        for (dy in (baseDy - refineRadius)..(baseDy + refineRadius)) {
            if (abs(dy) > maxSearchPx) continue
            for (dx in (baseDx - refineRadius)..(baseDx + refineRadius)) {
                if (abs(dx) > maxSearchPx) continue
                var sad = 0L
                var y = fyStart
                while (y < fyEnd) {
                    val rRow = y * width
                    val tRow = (y + dy) * width
                    var x = fxStart
                    while (x < fxEnd) {
                        val rv = refLuma[rRow + x].toInt() and 0xFF
                        val tv = targetLuma[tRow + x + dx].toInt() and 0xFF
                        sad += abs(rv - tv)
                        x += stride
                    }
                    y += stride
                }
                if (sad < bestFineSad) {
                    bestFineSad = sad
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        return AlignmentShift(bestDx, bestDy)
    }

    private fun downsample4x(
        src: ByteArray,
        w: Int,
        h: Int,
        cw: Int,
        ch: Int
    ): IntArray {
        val out = IntArray(cw * ch)
        for (cy in 0 until ch) {
            val sy = min(h - 2, cy * 4)
            val row0 = sy * w
            val row1 = (sy + 2) * w
            val dstRow = cy * cw
            for (cx in 0 until cw) {
                val sx = min(w - 2, cx * 4)
                val s = (src[row0 + sx].toInt() and 0xFF) +
                    (src[row0 + sx + 2].toInt() and 0xFF) +
                    (src[row1 + sx].toInt() and 0xFF) +
                    (src[row1 + sx + 2].toInt() and 0xFF)
                out[dstRow + cx] = s shr 2
            }
        }
        return out
    }
}
