package com.xgif.downloader.core

import android.graphics.Bitmap
import android.util.Log
import java.io.File

/**
 * Decodes a grid of timestamps into bitmaps, in order.
 *
 * Seeking once per timestamp is the slow path: on the reference emulator
 * [android.media.MediaMetadataRetriever] starts a new decoder for every frame,
 * about 90ms each, so 66 frames take ~6s. A source that implements
 * [GifConverter.FrameSource.framesAt] walks the clip once instead, and that is
 * what this pass tries first.
 *
 * The per-timestamp loop stays for sources that can only seek, and for filling
 * the occasional hole. It stays single-threaded: a second decoder does not make
 * the platform codec faster.
 */
object FrameSampling {

    private const val TAG = "XGif"

    data class Result(
        val frames: List<Bitmap?>,
        val budgetExceeded: Boolean,
    ) {
        val decoded: Int get() = frames.count { it != null }
    }

    fun decode(
        factory: GifConverter.FrameFactory,
        source: File,
        timesUs: LongArray,
        outWidth: Int,
        outHeight: Int,
        primary: GifConverter.FrameSource,
        budgetMs: Long = 0L,
        isCancelled: () -> Boolean = { false },
        onFrame: (Int) -> Unit = {},
    ): Result {
        if (timesUs.isEmpty()) return Result(emptyList(), false)

        val frames = arrayOfNulls<Bitmap>(timesUs.size)
        val deadline = if (budgetMs > 0L) System.currentTimeMillis() + budgetMs else Long.MAX_VALUE
        var budgetExceeded = false

        val batched = primary.framesAt(timesUs)
        if (batched != null) {
            for (index in timesUs.indices) {
                val bmp = batched.getOrNull(index)
                if (bmp == null) continue
                if (isCancelled() || System.currentTimeMillis() > deadline) {
                    bmp.recycle()
                    for (rest in index + 1 until timesUs.size) batched.getOrNull(rest)?.recycle()
                    if (System.currentTimeMillis() > deadline) {
                        Log.w(TAG, "sampling budget exceeded after $index/${timesUs.size} frames")
                        budgetExceeded = true
                    }
                    break
                }
                frames[index] = scale(bmp, outWidth, outHeight)
                onFrame(index + 1)
            }
        } else {
            for (index in timesUs.indices) {
                if (isCancelled()) break
                if (System.currentTimeMillis() > deadline) {
                    Log.w(TAG, "sampling budget exceeded after $index/${timesUs.size} frames")
                    budgetExceeded = true
                    break
                }

                val t = timesUs[index]
                // A decoder can refuse a timestamp it has no frame for (clip end,
                // damaged index); retrying earlier within the same step recovers
                // those, and costs nothing when the first call worked.
                val bmp = primary.frameAt(t, outWidth, outHeight)
                    ?: primary.frameAt((t / 2).coerceAtLeast(0L), outWidth, outHeight)
                    ?: continue
                frames[index] = scale(bmp, outWidth, outHeight)
                onFrame(index + 1)
            }
        }

        // Fill holes (decoder hiccups) on a fresh instance, bounded so a
        // device-wide decode failure cannot become a long retry loop.
        val missing = frames.indices.filter { frames[it] == null }
        if (missing.isNotEmpty() && missing.size < timesUs.size && !isCancelled()) {
            runCatching {
                factory.open(source)?.use { fs ->
                    for (i in missing.take(RETRY_LIMIT)) {
                        val bmp = fs.frameAt(timesUs[i]) ?: continue
                        frames[i] = scale(bmp, outWidth, outHeight)
                    }
                }
            }
        }

        return Result(frames.toList(), budgetExceeded)
    }

    private const val RETRY_LIMIT = 16

    private fun scale(bmp: Bitmap, w: Int, h: Int): Bitmap {
        if (bmp.width == w && bmp.height == h) return bmp
        val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }
}
