package com.xgif.downloader.core

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import com.xgif.downloader.gif.ColorQuantizer
import com.xgif.downloader.gif.GifEncoder
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Turns a downloaded MP4/GIF-encoded video into a real animated GIF.
 *
 * Pipeline:
 *  1. Probe the clip with [MediaMetadataRetriever] to learn duration and size.
 *  2. Sample frames on an even time grid at the requested FPS.
 *  3. Build one global palette from all sampled frames (so colours stay stable
 *     across the whole animation instead of flickering).
 *  4. Map each frame to palette indices (Floyd–Steinberg dither if enabled).
 *  5. Stream the frames through [GifEncoder], using delta transparency so
 *     unchanged regions cost almost nothing.
 */
class GifConverter(private val ff: FrameFactory = SystemFrameFactory()) {

    interface FrameFactory {
        /** Opens the best available decoder for [source], or null if none works. */
        fun open(source: File): FrameSource?
    }

    interface FrameSource : AutoCloseable {
        val width: Int
        val height: Int
        val durationMs: Long
        val frameRate: Double
        /** Decoder that produced this source, for diagnostics. */
        val name: String

        /**
         * One picture at [timeUs]. [outWidth] and [outHeight] are the size the
         * GIF will use; 0 means the decoder's own size. Sources that can scale
         * while converting YUV should do it here so discarded work stays small.
         */
        fun frameAt(timeUs: Long, outWidth: Int = 0, outHeight: Int = 0): Bitmap?

        /**
         * Every timestamp from one sequential decode, or null when this source
         * can only seek. Returned bitmaps belong to the caller.
         *
         * Seeking once per timestamp restarts a decoder each time (~90ms/frame
         * on the reference emulator). A source that can walk the file once
         * should do that here.
         */
        fun framesAt(timesUs: LongArray): List<Bitmap?>? = null
    }

    data class Progress(val stage: Stage, val done: Int, val total: Int) {
        enum class Stage { PROBING, SAMPLING, QUANTIZING, ENCODING }
        val fraction: Float
            get() = when (stage) {
                Stage.PROBING -> 0.02f
                Stage.SAMPLING -> 0.02f + 0.38f * ratio()
                Stage.QUANTIZING -> 0.40f + 0.20f * ratio()
                Stage.ENCODING -> 0.60f + 0.40f * ratio()
            }
        private fun ratio(): Float = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
    }

    data class Outcome(
        val width: Int,
        val height: Int,
        val frames: Int,
        val bytes: Long,
        val durationMs: Long,
    )

    class Cancelled : Exception("已取消")

    /** One sampling grid: which timestamps to decode and at what pixel size. */
    data class FrameGrid(
        val count: Int,
        val stepUs: Long,
        val width: Int,
        val height: Int,
    )

    /**
     * The grid an encode with [fps] and [maxWidth] uses.
     * Delegates to [Companion.frameGrid] so the size preview shares the exact
     * width, height and frame count the encoder will write.
     */
    fun frameGrid(
        durationMs: Long,
        fps: Int,
        srcWidth: Int,
        srcHeight: Int,
        maxWidth: Int,
    ): FrameGrid = Companion.frameGrid(durationMs, fps, srcWidth, srcHeight, maxWidth)

    private fun gridTimes(grid: FrameGrid): LongArray {
        val last = (grid.stepUs * grid.count - 1).coerceAtLeast(0L)
        return LongArray(grid.count) { i -> (i * grid.stepUs).coerceIn(0L, last) }
    }

    /**
     * Converts [source] to a GIF.
     */
    fun convert(
        source: File,
        target: File,
        settings: GifSettings,
        onProgress: (Progress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): Outcome {
        onProgress(Progress(Progress.Stage.PROBING, 0, 1))
        throwIfCancelled(isCancelled)

        val src = ff.open(source) ?: throw ConversionException(
            "这台设备的视频解码器无法读取该格式，请换一条推文或稍后重试",
        )
        src.use {
            if (src.width <= 0 || src.height <= 0) throw ConversionException("无法解析视频尺寸")

            val durationMs = src.durationMs.takeIf { it in 20..600_000 } ?: 3000L
            val grid = frameGrid(durationMs, settings.fps, src.width, src.height, settings.maxWidth)

            val frames = sample(source, src, grid, onProgress, isCancelled)
            try {
                if (frames.isEmpty()) throw ConversionException("这个视频里没有可用的画面帧")
                return encode(frames, grid.stepUs, settings, target, durationMs, onProgress, isCancelled)
            } finally {
                // These bitmaps were decoded here, so they belong to us.
                frames.forEach { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun sample(
        source: File,
        src: FrameSource,
        grid: FrameGrid,
        onProgress: (Progress) -> Unit,
        isCancelled: () -> Boolean,
    ): List<Bitmap> {
        onProgress(Progress(Progress.Stage.SAMPLING, 0, grid.count))
        val samplingStart = System.currentTimeMillis()

        val times = gridTimes(grid)
        val sampling = FrameSampling.decode(
            factory = ff,
            source = source,
            timesUs = times,
            outWidth = grid.width,
            outHeight = grid.height,
            primary = src,
            budgetMs = SAMPLING_BUDGET_MS,
            isCancelled = isCancelled,
            onFrame = { done -> onProgress(Progress(Progress.Stage.SAMPLING, done, grid.count)) },
        )

        val frames = sampling.frames.filterNotNull()
        Log.i(
            "XGif",
            "sampled ${frames.size}/${grid.count} frames in " +
                "${System.currentTimeMillis() - samplingStart}ms via ${src.name}" +
                if (sampling.budgetExceeded) " (budget exceeded)" else "",
        )

        // Every exit below must release what was decoded, so 取消 mid-sampling
        // cannot leak a few dozen full-size bitmaps.
        if (isCancelled()) {
            frames.forEach { it.recycle() }
            throw Cancelled()
        }
        if (sampling.budgetExceeded && frames.size < MIN_FRAMES) {
            frames.forEach { it.recycle() }
            throw ConversionException("这台设备解码这段视频太慢，请换台手机或换更短的视频")
        }
        return frames
    }

    private fun encode(
        frames: List<Bitmap>,
        stepUs: Long,
        settings: GifSettings,
        target: File,
        durationMs: Long,
        onProgress: (Progress) -> Unit,
        isCancelled: () -> Boolean,
    ): Outcome {
        val w = frames.first().width
        val h = frames.first().height
        val pixelsPerFrame = w * h

        // Reserve one palette slot for the transparent "unchanged" colour.
        // The colours follow the width actually emitted, not the tier that was
        // requested: a narrow clip keeps its own width whatever was tapped, so
        // a 358px encode must not pay for a 720p table.
        val maxColors = (minOf(settings.colors, GifSettings.colorsFor(w)) - 1).coerceIn(2, 255)
        val quantizer = ColorQuantizer(maxColors)

        // Sample pixels across all frames so every scene contributes colour.
        onProgress(Progress(Progress.Stage.QUANTIZING, 0, frames.size))
        val sampleStride = ((pixelsPerFrame * frames.size) / 400_000).coerceAtLeast(1)
        val samples = IntArray((pixelsPerFrame * frames.size / sampleStride).coerceAtLeast(1))
        var sIdx = 0
        for (bmp in frames) {
            val buf = IntArray(pixelsPerFrame)
            bmp.getPixels(buf, 0, w, 0, 0, w, h)
            var p = 0
            while (p < pixelsPerFrame && sIdx < samples.size) {
                samples[sIdx++] = buf[p]
                p += sampleStride
            }
        }
        quantizer.build(samples.copyOf(sIdx), step = 1)
        if (quantizer.size == 0) throw ConversionException("无法生成调色板")
        quantizer.prepareLookup()

        val palette = quantizer.palette()
        val transparentIndex = palette.size.coerceAtMost(255)
        val gifPalette = palette.copyOf(gifTableSize(palette.size))

        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".part")

        onProgress(Progress(Progress.Stage.ENCODING, 0, frames.size))
        val delayCentis = (stepUs / 10_000L).toInt().coerceIn(2, 100)
        var written = 0L
        val encodeStart = System.currentTimeMillis()
        try {
            BufferedOutputStream(FileOutputStream(tmp), 256 * 1024).use { out ->
                GifEncoder(out, w, h, gifPalette, loop = settings.loop).use { encoder ->
                    encoder.start()
                    frames.forEachIndexed { index, bmp ->
                        throwIfCancelled(isCancelled)
                        val indices = mapFrame(bmp, quantizer, settings.dither, transparentIndex)
                        encoder.addFrame(
                            indices,
                            GifEncoder.FrameOptions(
                                delayCentis = delayCentis,
                                optimizeDelta = index > 0,
                                transparentIndex = transparentIndex,
                            ),
                        )
                        onProgress(Progress(Progress.Stage.ENCODING, index + 1, frames.size))
                    }
                    encoder.finish()
                }
            }
            written = tmp.length()
            android.util.Log.i(
                "XGif",
                "encoded ${frames.size} frames in ${System.currentTimeMillis() - encodeStart}ms " +
                    "-> ${written} bytes",
            )
            if (written <= 0) throw ConversionException("生成的 GIF 是空文件")
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Throwable) {
            runCatching { tmp.delete() }
            throw e
        }

        return Outcome(
            width = w,
            height = h,
            frames = frames.size,
            bytes = written,
            durationMs = (stepUs * frames.size) / 1000,
        )
    }

    /** Maps one bitmap to palette indices, optionally dithering. */
    private fun mapFrame(
        bmp: Bitmap,
        quantizer: ColorQuantizer,
        dither: Boolean,
        transparentIndex: Int,
    ): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val argb = IntArray(w * h)
        bmp.getPixels(argb, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h)
        // Hoisted out of the pixel loop: palette() copies the array, so calling it
        // per pixel turned an O(pixels) pass into O(pixels * 256).
        val palette = quantizer.palette()

        if (!dither) {
            for (i in 0 until w * h) {
                val c = argb[i]
                out[i] = quantizer.indexOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toByte()
            }
            return out
        }

        // Floyd–Steinberg on three error buffers (only two rows needed).
        val curr = IntArray((w + 2) * 3)
        val next = IntArray((w + 2) * 3)
        for (y in 0 until h) {
            java.util.Arrays.fill(next, 0)
            var x = 0
            while (x < w) {
                val idx = y * w + x
                val c = argb[idx]
                val b = (x + 1) * 3
                val r = (((c shr 16) and 0xFF) + (curr[b] / 16)).coerceIn(0, 255)
                val g = (((c shr 8) and 0xFF) + (curr[b + 1] / 16)).coerceIn(0, 255)
                val bl = ((c and 0xFF) + (curr[b + 2] / 16)).coerceIn(0, 255)

                val pi = quantizer.indexOf(r, g, bl)
                val pc = palette[pi]
                out[idx] = pi.toByte()

                val er = (r - ((pc shr 16) and 0xFF)) 
                val eg = (g - ((pc shr 8) and 0xFF))
                val eb = (bl - (pc and 0xFF))

                // Distribute 7/16 right, 3/16 down-left, 5/16 down, 1/16 down-right.
                if (x + 1 < w) {
                    val o = b + 3
                    curr[o] += er * 7; curr[o + 1] += eg * 7; curr[o + 2] += eb * 7
                }
                if (x > 0) {
                    next[b - 3] += er * 3; next[b - 2] += eg * 3; next[b - 1] += eb * 3
                }
                next[b] += er * 5; next[b + 1] += eg * 5; next[b + 2] += eb * 5
                if (x + 1 < w) {
                    next[b + 3] += er; next[b + 4] += eg; next[b + 5] += eb
                }
                x++
            }
            System.arraycopy(next, 0, curr, 0, curr.size)
        }
        return out
    }

    private fun gifTableSize(paletteSize: Int): Int {
        var bits = 1
        while ((1 shl bits) < paletteSize) bits++
        return 1 shl bits
    }

    private fun throwIfCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) throw Cancelled()
    }

    class ConversionException(message: String) : Exception(message)

    companion object {
        /** Wall-clock ceiling for the frame-sampling stage. */
        private const val SAMPLING_BUDGET_MS = 45_000L

        /** Below this, a GIF is not meaningfully animated. */
        private const val MIN_FRAMES = 3

        /**
         * The grid an encode with [fps] and [maxWidth] uses.
         */
        fun frameGrid(
            durationMs: Long,
            fps: Int,
            srcWidth: Int,
            srcHeight: Int,
            maxWidth: Int,
        ): FrameGrid {
            val (outW, outH) = scaledSize(srcWidth, srcHeight, maxWidth)
            val count = ((durationMs / 1000.0) * fps.coerceIn(4, 24)).toInt().coerceIn(2, 400)
            return FrameGrid(count, durationMs * 1000L / count, outW, outH)
        }

        private fun scaledSize(srcW: Int, srcH: Int, maxWidth: Int): Pair<Int, Int> {
            if (srcW <= 0 || srcH <= 0) return 1 to 1
            if (srcW <= maxWidth) {
                // Still round to even numbers: cleaner for scaling artifacts.
                return (srcW / 2 * 2).coerceAtLeast(2) to (srcH / 2 * 2).coerceAtLeast(2)
            }
            val ratio = maxWidth.toDouble() / srcW
            val w = (srcW * ratio).toInt().coerceAtLeast(2)
            val h = (srcH * ratio).toInt().coerceAtLeast(2)
            return (w / 2 * 2).coerceAtLeast(2) to (h / 2 * 2).coerceAtLeast(2)
        }
    }
}

/**
 * Picks the best available frame source.
 *
 * Both platform paths are probed by actually decoding a frame, never by trusting
 * that configure() succeeding means frames will come out — several emulator
 * builds accept every input buffer and emit nothing.
 *
 * MediaCodec is preferred when it works because it samples exact timestamps;
 * MediaMetadataRetriever is the fallback for devices where MediaCodec is broken.
 * Each candidate is closed if it cannot produce a frame, so a failed probe never
 * leaks a codec.
 *
 * If no decoder accepts the file as-is, the container is normalised with
 * [Mp4Remuxer] and the whole chain is retried: some platforms reject files that
 * contain a `ctts` box and report zero tracks, and that is recoverable.
 *
 * Which of those won is remembered for the process lifetime ([DecoderMemo]).
 * Without it every open — including the preview and each parallel sampling
 * worker — repeats ~1.8s of probes that are already known to fail on this
 * device, which is most of the "抽取画面" wait on affected hardware.
 */
class SystemFrameFactory : GifConverter.FrameFactory {

    override fun open(source: File): GifConverter.FrameSource? {
        // Learned device preference first: same container flavour, same decoder.
        if (DecoderMemo.normalisedFirst) {
            normalisedFor(source)?.let { file ->
                attempt(file, DecoderMemo.order)?.let { (kind, src) ->
                    DecoderMemo.record(kind, normalised = true)
                    return src
                }
            }
        }

        attempt(source, DecoderMemo.order)?.let { (kind, src) ->
            DecoderMemo.record(kind, normalised = false)
            return src
        }

        // The file parsed but nothing would decode it. Retry once against a
        // normalised container before giving up.
        val normalised = normalisedFor(source) ?: run {
            Log.w(TAG, "container normalisation not possible for ${source.name}")
            return null
        }
        Log.i(TAG, "retrying decode on normalised container (${normalised.length()} bytes)")
        val result = attempt(normalised, DecoderMemo.order)
        if (result == null) {
            Log.e(TAG, "normalised container also failed to decode")
            return null
        }
        DecoderMemo.record(result.first, normalised = true)
        return result.second
    }

    /**
     * The normalised copy for [source], remuxing on first use. Kept around
     * afterwards: re-remuxing for every worker would rewrite the clip's bytes
     * several times per conversion.
     */
    private fun normalisedFor(source: File): File? {
        val target = File(source.parentFile, source.nameWithoutExtension + ".normalised.mp4")
        if (target.exists() && target.lastModified() >= source.lastModified()) return target
        val remuxed = Mp4Remuxer.remux(source, target) ?: return null
        Log.i(TAG, "normalised container (droppedCtts=${remuxed.droppedCtts}, ${remuxed.bytes} bytes)")
        return remuxed.file
    }

    /** Tries each decoder kind in [order] and reports which one worked. */
    private fun attempt(
        source: File,
        order: List<DecoderKind>,
    ): Pair<DecoderKind, GifConverter.FrameSource>? {
        for (kind in order) {
            val src = openWith(kind, source) ?: continue
            Log.i(TAG, "using ${src.name} (${src.width}x${src.height}) on ${source.name}")
            return kind to src
        }
        return null
    }

    private fun openWith(kind: DecoderKind, source: File): GifConverter.FrameSource? = when (kind) {
        DecoderKind.MANUAL -> runCatching { ManualMp4FrameSource.openWithAnyDecoder(source) }
            .onFailure { Log.d(TAG, "manual path threw: ${it.message}") }
            .getOrNull()
        DecoderKind.CODEC -> runCatching { CodecFrameSource.openIfUsable(source) }
            .onFailure { Log.d(TAG, "MediaCodec path threw: ${it.message}") }
            .getOrNull()
        DecoderKind.RETRIEVER -> RetrieverFrameSource.openIfUsable(source)
    }

    private companion object {
        const val TAG = "XGif"
    }
}

/** Decoder paths, in the order they are tried before anything is known. */
private enum class DecoderKind { MANUAL, CODEC, RETRIEVER }

/**
 * What worked on this device, shared by every [SystemFrameFactory] instance so
 * the preview, the converter and the parallel sampling workers all skip the
 * same dead ends.
 */
private object DecoderMemo {
    @Volatile
    var order: List<DecoderKind> = DecoderKind.entries.toList()

    @Volatile
    var normalisedFirst: Boolean = false

    fun record(kind: DecoderKind, normalised: Boolean) {
        normalisedFirst = normalised
        order = buildList {
            add(kind)
            DecoderKind.entries.forEach { if (it != kind) add(it) }
        }
    }
}

/**
 * MediaMetadataRetriever-based source. Less precise than [CodecFrameSource] but
 * available on every device, so it stays as the fallback.
 */
private class RetrieverFrameSource(
    private val retriever: android.media.MediaMetadataRetriever,
    override val width: Int,
    override val height: Int,
    override val durationMs: Long,
    override val frameRate: Double,
    private val videoFrameCount: Int,
) : GifConverter.FrameSource {

    override val name: String get() = "MediaMetadataRetriever"

    @Suppress("DEPRECATION")
    override fun frameAt(timeUs: Long, outWidth: Int, outHeight: Int): Bitmap? = runCatching {
        val t = timeUs.coerceAtLeast(0L)
        // Still one seek per call. [framesAt] is the path that avoids that;
        // this remains for a clip too large to materialise in one batch.
        if (android.os.Build.VERSION.SDK_INT >= 27 && outWidth >= 2 && outHeight >= 2) {
            retriever.getScaledFrameAtTime(
                t,
                android.media.MediaMetadataRetriever.OPTION_CLOSEST,
                outWidth,
                outHeight,
            )
        } else {
            retriever.getFrameAtTime(t, android.media.MediaMetadataRetriever.OPTION_CLOSEST)
        }
    }.getOrNull()

    /**
     * One decoder walk via [android.media.MediaMetadataRetriever.getFramesAtIndex].
     * Calling [frameAt] instead restarts `OMX.google.h264.decoder` per timestamp,
     * which is the whole multi-second 抽取画面 wait on devices whose MediaCodec
     * byte-buffer path cannot produce pictures.
     */
    override fun framesAt(timesUs: LongArray): List<Bitmap?>? {
        if (android.os.Build.VERSION.SDK_INT < 30 || timesUs.isEmpty()) return null
        val count = usableFrameCount()
        if (count < 2) return null
        val pixels = width.toLong() * height.toLong() * 4L * count
        if (pixels <= 0L || pixels > MAX_BATCH_BYTES) {
            Log.i(TAG, "retriever batch skipped ($count frames, ${pixels / (1024 * 1024)}MB)")
            return null
        }
        val started = System.currentTimeMillis()
        val decoded = try {
            retriever.getFramesAtIndex(0, count)
        } catch (e: Throwable) {
            Log.w(TAG, "retriever batch failed: ${e.message}")
            return null
        }
        if (decoded.size < 2) {
            decoded.forEach { it.recycle() }
            return null
        }
        Log.i(
            TAG,
            "retriever batch ${decoded.size} frames in ${System.currentTimeMillis() - started}ms",
        )
        val durationUs = durationMs * 1000L
        if (durationUs <= 0L) {
            decoded.forEach { it.recycle() }
            return null
        }
        val used = BooleanArray(decoded.size)
        val out = ArrayList<Bitmap?>(timesUs.size)
        for (t in timesUs) {
            val index = ((t.coerceAtLeast(0L) * decoded.size + durationUs - 1) / durationUs)
                .toInt()
                .coerceIn(0, decoded.lastIndex)
            val bmp = decoded[index]
            out += if (used[index]) {
                runCatching { bmp.copy(bmp.config ?: Bitmap.Config.ARGB_8888, false) }.getOrNull()
            } else {
                used[index] = true
                bmp
            }
        }
        for (i in decoded.indices) {
            if (!used[i]) decoded[i].recycle()
        }
        return out
    }

    private fun usableFrameCount(): Int {
        if (videoFrameCount >= 2) return videoFrameCount.coerceAtMost(MAX_BATCH_FRAMES)
        if (frameRate > 1.0 && durationMs > 0L) {
            return (durationMs * frameRate / 1000.0).toInt().coerceIn(2, MAX_BATCH_FRAMES)
        }
        return 0
    }

    override fun close() {
        runCatching { retriever.release() }
    }

    companion object {
        private const val TAG = "XGif"

        /** Full-size ARGB for every source frame. Past this, seek one timestamp at a time. */
        private const val MAX_BATCH_BYTES = 96L * 1024 * 1024
        private const val MAX_BATCH_FRAMES = 800

        /** Returns null when the retriever cannot see a usable video track. */
        fun openIfUsable(source: File): RetrieverFrameSource? {
            val retriever = android.media.MediaMetadataRetriever()
            return try {
                retriever.setDataSource(source.absolutePath)
                val w = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                val h = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                if (w <= 0 || h <= 0) {
                    runCatching { retriever.release() }
                    return null
                }
                // Confirm an actual frame comes out, not just metadata.
                val probe = retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (probe == null) {
                    runCatching { retriever.release() }
                    return null
                }
                probe.recycle()
                    val durFromRetriever = retriever
                        .extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                    // Some extractor builds report duration in track ticks instead
                    // of milliseconds. Our own parser is authoritative, so prefer
                    // it whenever the retriever's number looks scaled down.
                    val parsed = Mp4SampleReader.read(source)
                    val durFromParser = parsed?.durationMs ?: 0L
                    val dur = when {
                        durFromParser > 0 && durFromRetriever > 0 ->
                            if (durFromParser > durFromRetriever * 5) durFromParser else durFromRetriever
                        durFromParser > 0 -> durFromParser
                        else -> durFromRetriever
                    }
                    val fps = retriever
                        .extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                        ?.toDoubleOrNull() ?: 0.0
                    val metaCount = if (android.os.Build.VERSION.SDK_INT >= 28) {
                        retriever.extractMetadata(
                            android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT,
                        )?.toIntOrNull() ?: 0
                    } else {
                        0
                    }
                    val frameCount = when {
                        (parsed?.samples?.size ?: 0) >= 2 -> parsed!!.samples.size
                        metaCount >= 2 -> metaCount
                        else -> 0
                    }
                    RetrieverFrameSource(retriever, w, h, dur, fps, frameCount)
            } catch (e: Throwable) {
                runCatching { retriever.release() }
                null
            }
        }
    }
}
