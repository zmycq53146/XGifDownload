package com.xgif.downloader.core

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import java.nio.ByteBuffer

/**
 * Turns a decoder's YUV (or already-packed) output into an ARGB bitmap.
 *
 * MediaCodec's byte-buffer output is YUV, not RGB. Copying plane 0 into an
 * ARGB bitmap reads the luma plane as if it were pixels, so the probe either
 * sees an empty frame or a garbage one and the converter falls back to
 * [MediaMetadataRetriever], which starts a new decoder per timestamp.
 */
internal object FrameImages {

    private const val TAG = "XGif"
    private const val COLOR_YUV420_PLANAR = 19
    private const val COLOR_YUV420_PACKED_PLANAR = 20
    private const val COLOR_YUV420_SEMIPLANAR = 21
    private const val COLOR_QCOM_YUV420_SEMIPLANAR = 0x7FA30C00

    /** Above this, a vendor decoder stops sleeping to match the video frame rate. */
    private const val FAST_OPERATING_RATE = 1000f

    private var scratch = IntArray(0)
    private var logged = false

    fun isFullRange(format: MediaFormat?): Boolean {
        if (format == null || !format.containsKey(MediaFormat.KEY_COLOR_RANGE)) return false
        return format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL
    }

    /**
     * Asks the decoder to run as fast as it can. Without this, a lot of
     * hardware decoders deliver about one frame per frame-duration.
     * Failure is ignored: the key is a hint, and a codec that rejects it
     * still decodes.
     */
    fun requestMaxThroughput(codec: MediaCodec) {
        val params = Bundle()
        params.putFloat(MediaFormat.KEY_OPERATING_RATE, FAST_OPERATING_RATE)
        params.putInt(MediaFormat.KEY_PRIORITY, 0)
        runCatching { codec.setParameters(params) }
    }

    fun fromImage(image: Image, outWidth: Int, outHeight: Int, fullRange: Boolean): Bitmap? {
        if (image.planes.isEmpty()) return null
        val yuv = image.format == ImageFormat.YUV_420_888 ||
            (image.planes.size >= 3 && image.planes[0].pixelStride == 1)
        val bmp = if (yuv) {
            fromYuvImage(image, outWidth, outHeight, fullRange)
        } else {
            packed(image)
        } ?: return null
        return fit(bmp, outWidth, outHeight)
    }

    fun fromBuffer(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        format: MediaFormat,
        outWidth: Int,
        outHeight: Int,
    ): Bitmap? {
        if (info.size <= 0) return null
        val codedW = format.integer(MediaFormat.KEY_WIDTH)
        val codedH = format.integer(MediaFormat.KEY_HEIGHT)
        if (codedW <= 0 || codedH <= 0) return null

        val cropLeft = format.integer(MediaFormat.KEY_CROP_LEFT, 0)
        val cropTop = format.integer(MediaFormat.KEY_CROP_TOP, 0)
        val cropRight = format.integer(MediaFormat.KEY_CROP_RIGHT, codedW - 1)
        val cropBottom = format.integer(MediaFormat.KEY_CROP_BOTTOM, codedH - 1)
        val srcW = (cropRight - cropLeft + 1).coerceAtLeast(1)
        val srcH = (cropBottom - cropTop + 1).coerceAtLeast(1)
        val stride = format.integer(MediaFormat.KEY_STRIDE, codedW).coerceAtLeast(srcW)
        val slice = format.integer(MediaFormat.KEY_SLICE_HEIGHT, codedH).coerceAtLeast(srcH)
        val color = format.integer(MediaFormat.KEY_COLOR_FORMAT, 0)
        val fullRange = isFullRange(format)

        val dup = buffer.duplicate()
        val start = info.offset.coerceAtLeast(0)
        val end = (info.offset + info.size).coerceAtMost(dup.capacity())
        if (end <= start) return null
        dup.position(start)
        dup.limit(end)
        val bytes = ByteArray(dup.remaining())
        dup.get(bytes)

        val semi = color == COLOR_YUV420_SEMIPLANAR || color == COLOR_QCOM_YUV420_SEMIPLANAR
        val planar = color == COLOR_YUV420_PLANAR || color == COLOR_YUV420_PACKED_PLANAR
        val bmp = when {
            semi -> semiplanar(bytes, srcW, srcH, stride, slice, cropLeft, cropTop, outWidth, outHeight, fullRange)
            planar -> planar(bytes, srcW, srcH, stride, slice, cropLeft, cropTop, outWidth, outHeight, fullRange)
            else -> null
        } ?: return null
        logOnce("buffer yuv color=0x${color.toString(16)} ${srcW}x$srcH stride=$stride -> ${bmp.width}x${bmp.height}")
        return bmp
    }

    private fun fromYuvImage(image: Image, outWidth: Int, outHeight: Int, fullRange: Boolean): Bitmap? {
        if (image.planes.size < 3) return null
        val crop = image.cropRect
        val srcW = crop.width().takeIf { it > 0 } ?: image.width
        val srcH = crop.height().takeIf { it > 0 } ?: image.height
        val y = plane(image.planes[0]) ?: return null
        val u = plane(image.planes[1]) ?: return null
        val v = plane(image.planes[2]) ?: return null
        val bmp = render(
            srcW = srcW,
            srcH = srcH,
            y = y, yBase = y.base + crop.top * y.rowStride + crop.left * y.pixelStride,
            u = u, uBase = u.base + (crop.top / 2) * u.rowStride + (crop.left / 2) * u.pixelStride,
            v = v, vBase = v.base + (crop.top / 2) * v.rowStride + (crop.left / 2) * v.pixelStride,
            dstW = destWidth(srcW, outWidth, outHeight),
            dstH = destHeight(srcH, outWidth, outHeight),
            fullRange = fullRange,
        ) ?: return null
        logOnce("image yuv format=${image.format} planes=${image.planes.size} ${srcW}x$srcH -> ${bmp.width}x${bmp.height}")
        return bmp
    }

    private fun packed(image: Image): Bitmap? {
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0 || image.planes.isEmpty()) return null
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        if (pixelStride < 2 || rowStride <= 0) return null
        val paddedWidth = w + (rowStride - pixelStride * w) / pixelStride
        if (paddedWidth <= 0) return null
        val bmp = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888)
        plane.buffer.rewind()
        bmp.copyPixelsFromBuffer(plane.buffer)
        if (paddedWidth == w) return bmp
        val cropped = Bitmap.createBitmap(bmp, 0, 0, w, h)
        bmp.recycle()
        return cropped
    }

    private fun fit(bmp: Bitmap, outWidth: Int, outHeight: Int): Bitmap {
        val dstW = destWidth(bmp.width, outWidth, outHeight)
        val dstH = destHeight(bmp.height, outWidth, outHeight)
        if (bmp.width == dstW && bmp.height == dstH) return bmp
        val scaled = Bitmap.createScaledBitmap(bmp, dstW, dstH, true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    private fun planar(
        bytes: ByteArray,
        srcW: Int,
        srcH: Int,
        stride: Int,
        slice: Int,
        cropLeft: Int,
        cropTop: Int,
        outWidth: Int,
        outHeight: Int,
        fullRange: Boolean,
    ): Bitmap? {
        val chromaStride = (stride / 2).coerceAtLeast(1)
        val ySize = stride * slice
        val cSize = chromaStride * (slice / 2)
        if (ySize + cSize * 2 > bytes.size) return null
        val y = Plane(bytes, 0, stride, 1)
        val u = Plane(bytes, ySize, chromaStride, 1)
        val v = Plane(bytes, ySize + cSize, chromaStride, 1)
        return render(
            srcW, srcH,
            y, y.base + cropTop * y.rowStride + cropLeft,
            u, u.base + (cropTop / 2) * u.rowStride + cropLeft / 2,
            v, v.base + (cropTop / 2) * v.rowStride + cropLeft / 2,
            destWidth(srcW, outWidth, outHeight),
            destHeight(srcH, outWidth, outHeight),
            fullRange,
        )
    }

    private fun semiplanar(
        bytes: ByteArray,
        srcW: Int,
        srcH: Int,
        stride: Int,
        slice: Int,
        cropLeft: Int,
        cropTop: Int,
        outWidth: Int,
        outHeight: Int,
        fullRange: Boolean,
    ): Bitmap? {
        val ySize = stride * slice
        if (ySize + stride * (slice / 2) > bytes.size) return null
        val y = Plane(bytes, 0, stride, 1)
        // NV12: interleaved U then V.
        val uBase = ySize
        val vBase = ySize + 1
        val uv = Plane(bytes, 0, stride, 2)
        return render(
            srcW, srcH,
            y, y.base + cropTop * stride + cropLeft,
            uv, uBase + (cropTop / 2) * stride + (cropLeft / 2) * 2,
            uv, vBase + (cropTop / 2) * stride + (cropLeft / 2) * 2,
            destWidth(srcW, outWidth, outHeight),
            destHeight(srcH, outWidth, outHeight),
            fullRange,
        )
    }

    private fun render(
        srcW: Int,
        srcH: Int,
        y: Plane,
        yBase: Int,
        u: Plane,
        uBase: Int,
        v: Plane,
        vBase: Int,
        dstW: Int,
        dstH: Int,
        fullRange: Boolean,
    ): Bitmap? {
        if (srcW <= 1 || srcH <= 1 || dstW <= 1 || dstH <= 1) return null
        val chromaW = (srcW + 1) / 2
        val chromaH = (srcH + 1) / 2
        if (!fits(y, yBase, srcW, srcH)) return null
        if (!fits(u, uBase, chromaW, chromaH)) return null
        if (!fits(v, vBase, chromaW, chromaH)) return null

        val pixels = scratch(dstW * dstH)
        // Index maps keep the inner loop to a few array reads. A per-pixel
        // function call here measured ~23ms/frame on the reference emulator,
        // which was almost the entire sampling wait.
        val xMap = IntArray(dstW) { col -> (col * srcW / dstW).coerceIn(0, srcW - 1) }
        val yMap = IntArray(dstH) { row -> (row * srcH / dstH).coerceIn(0, srcH - 1) }
        val cxMap = IntArray(dstW) { xMap[it] / 2 }
        val cyMap = IntArray(dstH) { (yMap[it] / 2).coerceAtMost(chromaH - 1) }
        var i = 0
        for (row in 0 until dstH) {
            val yRow = yBase + yMap[row] * y.rowStride
            val uRow = uBase + cyMap[row] * u.rowStride
            val vRow = vBase + cyMap[row] * v.rowStride
            val uPix = u.pixelStride
            val vPix = v.pixelStride
            val yPix = y.pixelStride
            val yBytes = y.bytes
            val uBytes = u.bytes
            val vBytes = v.bytes
            for (col in 0 until dstW) {
                val yy = yBytes[yRow + xMap[col] * yPix].toInt() and 0xFF
                val uu = uBytes[uRow + cxMap[col] * uPix].toInt() and 0xFF
                val vv = vBytes[vRow + cxMap[col] * vPix].toInt() and 0xFF
                pixels[i++] = argb(yy, uu, vv, fullRange)
            }
        }
        val bmp = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, dstW, 0, 0, dstW, dstH)
        return bmp
    }

    private fun fits(plane: Plane, base: Int, width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        val last = base + (height - 1) * plane.rowStride + (width - 1) * plane.pixelStride
        return base >= 0 && last < plane.bytes.size
    }

    private fun argb(y: Int, u: Int, v: Int, fullRange: Boolean): Int {
        val r: Int
        val g: Int
        val b: Int
        if (fullRange) {
            val d = u - 128
            val e = v - 128
            r = y + ((359 * e) shr 8)
            g = y - ((88 * d + 183 * e) shr 8)
            b = y + ((454 * d) shr 8)
        } else {
            val c = y - 16
            val d = u - 128
            val e = v - 128
            r = (298 * c + 409 * e + 128) shr 8
            g = (298 * c - 100 * d - 208 * e + 128) shr 8
            b = (298 * c + 516 * d + 128) shr 8
        }
        return (0xFF shl 24) or
            (r.coerceIn(0, 255) shl 16) or
            (g.coerceIn(0, 255) shl 8) or
            b.coerceIn(0, 255)
    }

    private fun destWidth(srcW: Int, outWidth: Int, outHeight: Int): Int =
        if (outWidth >= 2 && outHeight >= 2) outWidth else srcW

    private fun destHeight(srcH: Int, outWidth: Int, outHeight: Int): Int =
        if (outWidth >= 2 && outHeight >= 2) outHeight else srcH

    private fun plane(plane: Image.Plane): Plane? {
        val buf = plane.buffer.duplicate()
        val base = buf.position()
        buf.clear()
        if (buf.remaining() <= 0 || plane.rowStride <= 0 || plane.pixelStride <= 0) return null
        val bytes = ByteArray(buf.remaining())
        buf.get(bytes)
        return Plane(bytes, base, plane.rowStride, plane.pixelStride)
    }

    private fun scratch(size: Int): IntArray {
        if (scratch.size < size) scratch = IntArray(size)
        return scratch
    }

    private fun logOnce(message: String) {
        if (logged) return
        logged = true
        Log.i(TAG, message)
    }

    private fun MediaFormat.integer(key: String, fallback: Int = -1): Int {
        if (!containsKey(key)) return fallback
        return runCatching { getInteger(key) }.getOrDefault(fallback)
    }

    private class Plane(
        val bytes: ByteArray,
        val base: Int,
        val rowStride: Int,
        val pixelStride: Int,
    )
}
