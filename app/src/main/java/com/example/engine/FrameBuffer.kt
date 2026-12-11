package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Compact, flat-array frame representation optimized for zero-allocation-loop DSP.
 * Stores packed ARGB_8888 pixels alongside an 8-bit luma plane (0..255 stored unsigned in Byte).
 */
class FrameBuffer(
    val width: Int,
    val height: Int,
    val argb: IntArray,
    val luma: ByteArray,
    val sliceIndex: Int = 0,
    val diopter: Float = 0f
) {
    fun toBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(argb, 0, width, 0, 0, width, height)
        return bmp
    }

    companion object {
        fun fromBitmap(
            bitmap: Bitmap,
            sliceIndex: Int = 0,
            diopter: Float = 0f,
            maxLongEdge: Int = 2560
        ): FrameBuffer {
            val scaled = scaleDownIfNeeded(bitmap, maxLongEdge)
            val w = scaled.width
            val h = scaled.height
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            val luma = ByteArray(w * h)
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // BT.601 fast integer luma
                luma[i] = ((77 * r + 150 * g + 29 * b) shr 8).toByte()
            }
            if (scaled !== bitmap) {
                scaled.recycle()
            }
            return FrameBuffer(w, h, pixels, luma, sliceIndex, diopter)
        }

        /**
         * Ultra-fast zero-JPEG YUV_420_888 -> rotated FrameBuffer converter.
         * Handles arbitrary plane strides and 0/90/180/270 degree camera sensor rotations in one pass.
         */
        fun fromYuvImageProxy(
            image: ImageProxy,
            sliceIndex: Int = 0,
            diopter: Float = 0f
        ): FrameBuffer {
            val srcW = image.width
            val srcH = image.height
            val rotation = ((image.imageInfo.rotationDegrees % 360) + 360) % 360

            val planes = image.planes
            val yPlane = planes[0]
            val uPlane = planes[1]
            val vPlane = planes[2]

            val yBuf = copyBuffer(yPlane.buffer)
            val uBuf = copyBuffer(uPlane.buffer)
            val vBuf = copyBuffer(vPlane.buffer)

            val yRowStride = yPlane.rowStride
            val yPixStride = yPlane.pixelStride
            val uRowStride = uPlane.rowStride
            val uPixStride = uPlane.pixelStride
            val vRowStride = vPlane.rowStride
            val vPixStride = vPlane.pixelStride

            val dstW = if (rotation == 90 || rotation == 270) srcH else srcW
            val dstH = if (rotation == 90 || rotation == 270) srcW else srcH

            val argb = IntArray(dstW * dstH)
            val luma = ByteArray(dstW * dstH)

            for (sy in 0 until srcH) {
                val yRowOff = sy * yRowStride
                val uvY = sy shr 1
                val uRowOff = uvY * uRowStride
                val vRowOff = uvY * vRowStride

                for (sx in 0 until srcW) {
                    val yVal = (yBuf[yRowOff + sx * yPixStride].toInt() and 0xFF)
                    val uvX = sx shr 1
                    val uVal = (uBuf[uRowOff + uvX * uPixStride].toInt() and 0xFF) - 128
                    val vVal = (vBuf[vRowOff + uvX * vPixStride].toInt() and 0xFF) - 128

                    // Fast fixed-point BT.601 YUV -> RGB
                    val y1192 = max(0, yVal - 16) * 298
                    var r = (y1192 + 409 * vVal + 128) shr 8
                    var g = (y1192 - 100 * uVal - 208 * vVal + 128) shr 8
                    var b = (y1192 + 516 * uVal + 128) shr 8

                    if (r < 0) r = 0 else if (r > 255) r = 255
                    if (g < 0) g = 0 else if (g > 255) g = 255
                    if (b < 0) b = 0 else if (b > 255) b = 255

                    val dstIdx = when (rotation) {
                        90 -> sx * dstW + (dstW - 1 - sy)
                        180 -> (dstH - 1 - sy) * dstW + (dstW - 1 - sx)
                        270 -> (dstH - 1 - sx) * dstW + sy
                        else -> sy * dstW + sx
                    }

                    argb[dstIdx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    luma[dstIdx] = yVal.toByte()
                }
            }

            return FrameBuffer(dstW, dstH, argb, luma, sliceIndex, diopter)
        }

        /**
         * Decodes a full-resolution JPEG or YUV ImageCapture ImageProxy into a bounded FrameBuffer.
         */
        fun fromImageCaptureProxy(
            image: ImageProxy,
            sliceIndex: Int = 0,
            diopter: Float = 0f,
            maxLongEdge: Int = 2560
        ): FrameBuffer {
            if (image.format == ImageFormat.YUV_420_888) {
                return fromYuvImageProxy(image, sliceIndex, diopter)
            }
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            val longEdge = max(boundsOpts.outWidth, boundsOpts.outHeight)
            var sampleSize = 1
            while (longEdge / (sampleSize * 2) >= maxLongEdge) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                ?: throw IllegalStateException("Failed to decode captured frame")

            val rotation = image.imageInfo.rotationDegrees
            val upright = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(
                    decoded, 0, 0, decoded.width, decoded.height, matrix, true
                )
                if (rotated !== decoded) decoded.recycle()
                rotated
            } else {
                decoded
            }

            val fb = fromBitmap(upright, sliceIndex, diopter, maxLongEdge)
            upright.recycle()
            return fb
        }

        private fun copyBuffer(buf: ByteBuffer): ByteArray {
            val dup = buf.duplicate()
            dup.rewind()
            val arr = ByteArray(dup.remaining())
            dup.get(arr)
            return arr
        }

        private fun scaleDownIfNeeded(bitmap: Bitmap, maxLongEdge: Int): Bitmap {
            val longEdge = max(bitmap.width, bitmap.height)
            if (longEdge <= maxLongEdge) return bitmap
            val scale = maxLongEdge.toFloat() / longEdge.toFloat()
            val nw = max(1, (bitmap.width * scale).toInt())
            val nh = max(1, (bitmap.height * scale).toInt())
            return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        }
    }
}
