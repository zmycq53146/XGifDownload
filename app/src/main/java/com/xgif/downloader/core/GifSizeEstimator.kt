package com.xgif.downloader.core

import kotlin.math.sqrt

/**
 * Predicts the GIF this app will write, without encoding it.
 *
 * The converter dithers by default. Floyd–Steinberg then makes photographic
 * frames differ almost everywhere, so the delta pass barely shrinks them and
 * the file size stays close to pixels × frames × a bytes-per-pixel rate. That
 * rate falls as the frame gets larger, because LZW gets more repeated runs.
 *
 * Fitted on the tweet_frames fixture with dither on:
 *   200×206 × 16 frames → 427,021 bytes (0.648 B/px)
 *   120×122 × 16 frames → within a few percent of the same curve
 * `0.50 + 31/sqrt(pixels)` lands on both.
 *
 * Flat-colour clips compress much harder than this; the number is the
 * photographic case, which is what X's "GIFs" actually are.
 */
object GifSizeEstimator {

    data class Estimate(
        val bytes: Long,
        val width: Int,
        val height: Int,
        val frames: Int,
    ) {
        /** `约 1.8 MB`, using the same rounding as a finished result. */
        val label: String get() = "约 ${Formatters.bytes(bytes)}"
    }

    /**
     * [maxWidth] and [fps] are the tier the user picked. Output pixels and
     * frame count come from [GifConverter.frameGrid], so the preview describes
     * the file the convert button will write.
     */
    fun estimate(
        srcWidth: Int,
        srcHeight: Int,
        durationMs: Long,
        maxWidth: Int,
        fps: Int,
    ): Estimate? {
        if (srcWidth <= 0 || srcHeight <= 0 || durationMs <= 0L || maxWidth <= 0 || fps <= 0) {
            return null
        }
        val grid = GifConverter.frameGrid(durationMs, fps, srcWidth, srcHeight, maxWidth)
        if (grid.width <= 0 || grid.height <= 0 || grid.count <= 0) return null
        val pixels = grid.width.toDouble() * grid.height
        val bytesPerPixel = BASE_BYTES_PER_PIXEL + SIZE_TERM / sqrt(pixels)
        val bytes = (pixels * grid.count * bytesPerPixel).toLong().coerceAtLeast(1L)
        return Estimate(bytes, grid.width, grid.height, grid.count)
    }

    /** Asymptote for a large dithered frame, in bytes of GIF per pixel. */
    private const val BASE_BYTES_PER_PIXEL = 0.50

    /** Extra bytes per pixel on small frames, scaled by 1/sqrt(pixel count). */
    private const val SIZE_TERM = 31.0
}
