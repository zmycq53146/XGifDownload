package com.xgif.downloader.core

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * Frame source backed by MediaCodec.
 *
 * Preferred over [MediaMetadataRetriever] for two reasons:
 *  - precise sampling: frames arrive in decode order, so we can pick the frame
 *    at each timestamp instead of snapping to the nearest keyframe.
 *  - reach: retriever returns 0x0 / null for clips some devices cannot probe,
 *    while MediaCodec can still decode them.
 */
class CodecFrameSource(private val file: File) : GifConverter.FrameSource {

    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private var format: MediaFormat? = null
    private val bufferInfo = MediaCodec.BufferInfo()

    private var inputDone = false
    private var outputDone = false

    /** The most recent decoded frame not yet handed to the caller. */
    private var heldFrame: Bitmap? = null
    private var heldTimestampUs = -1L

    private var wantW = 0
    private var wantH = 0
    private var emptiesThisCall = 0

    override val name: String get() = "MediaCodec"

    init {
        extractor.setDataSource(file.absolutePath)
        val idx = (0 until extractor.trackCount).firstOrNull { i ->
            extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: error("no video track")

        val fmt = extractor.getTrackFormat(idx)
        extractor.selectTrack(idx)
        format = fmt

        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val c = MediaCodec.createDecoderByType(mime)
        c.configure(fmt, null, null, 0)
        c.start()
        FrameImages.requestMaxThroughput(c)
        codec = c
    }

    override val width: Int
        get() = format?.getInteger(MediaFormat.KEY_WIDTH) ?: 0

    override val height: Int
        get() = format?.getInteger(MediaFormat.KEY_HEIGHT) ?: 0

    override val durationMs: Long
        get() {
            val fromFormat = format?.let { f ->
                if (!f.containsKey(MediaFormat.KEY_DURATION)) 0L else f.getLong(MediaFormat.KEY_DURATION) / 1000
            } ?: 0L
            // Cross-check against our own parser: some platform extractor builds
            // report a duration off by the track timescale, which would silently
            // change how many frames we sample.
            val fromParser = Mp4SampleReader.read(file)?.durationMs ?: 0L
            return when {
                fromParser > 0 && fromFormat > 0 ->
                    if (fromParser > fromFormat * 5) fromParser else fromFormat
                fromParser > 0 -> fromParser
                else -> fromFormat
            }
        }

    override val frameRate: Double
        get() {
            val f = format ?: return 0.0
            if (!f.containsKey(MediaFormat.KEY_FRAME_RATE)) return 0.0
            return runCatching { f.getInteger(MediaFormat.KEY_FRAME_RATE).toDouble() }.getOrDefault(0.0)
        }

    override fun frameAt(timeUs: Long, outWidth: Int, outHeight: Int): Bitmap? {
        wantW = outWidth
        wantH = outHeight
        emptiesThisCall = 0
        val c = codec ?: return null

        // A previously decoded frame may already be at or past the target.
        val held = heldFrame
        if (held != null && heldTimestampUs >= timeUs) {
            heldFrame = null
            return held
        }
        held?.let {
            heldFrame = null
            it.recycle()
        }

        var iterations = 0
        while (!outputDone && iterations++ < 2000) {
            feedInput(c)
            val decoded = drainUntil(c, timeUs)
            if (decoded != null) return decoded
            if (inputDone && outputDone) break
        }
        // Stream ended: hand back whatever we last decoded.
        return heldFrame.also { heldFrame = null }
    }

    private fun feedInput(c: MediaCodec) {
        if (inputDone) return
        val index = c.dequeueInputBuffer(2_000)
        if (index < 0) return
        val buf: ByteBuffer = c.getInputBuffer(index) ?: return
        buf.clear()
        val size = extractor.readSampleData(buf, 0)
        if (size < 0) {
            c.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
        } else {
            val pts = extractor.sampleTime.coerceAtLeast(0L)
            c.queueInputBuffer(index, 0, size, pts, 0)
            extractor.advance()
        }
    }

    /**
     * Pulls decoded frames until one lands at or after [targetUs].
     * Frames that come too early are recycled, except the newest one, which is
     * kept as a fallback for when the stream has no frame that late.
     */
    private fun drainUntil(c: MediaCodec, targetUs: Long): Bitmap? {
        var guard = 0
        while (guard++ < 400) {
            when (val index = c.dequeueOutputBuffer(bufferInfo, 2_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return null
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    format = c.outputFormat
                    continue
                }
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> continue
                in 0..Int.MAX_VALUE -> {
                    val eos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val pts = bufferInfo.presentationTimeUs
                    val hasPixels = bufferInfo.size > 0
                    val bmp = if (hasPixels) readOutput(c, index) else null
                    c.releaseOutputBuffer(index, false)
                    if (bmp == null) {
                        if (++emptiesThisCall >= EMPTY_ABORT && heldFrame == null) {
                            outputDone = true
                            return null
                        }
                    }

                    if (bmp != null) {
                        if (pts >= targetUs) {
                            heldTimestampUs = pts
                            return bmp
                        }
                        heldFrame?.recycle()
                        heldFrame = bmp
                        heldTimestampUs = pts
                    }
                    if (eos) {
                        outputDone = true
                        return null
                    }
                }
            }
        }
        return null
    }

    private fun readOutput(c: MediaCodec, index: Int): Bitmap? {
        return try {
            val fmt = runCatching { c.outputFormat }.getOrNull().also { if (it != null) format = it }
            val fullRange = FrameImages.isFullRange(fmt)
            val image: Image? = runCatching { c.getOutputImage(index) }.getOrNull()
            if (image != null) {
                try {
                    val result = FrameImages.fromImage(image, wantW, wantH, fullRange)
                    if (result != null) return result
                } finally {
                    image.close()
                }
            }
            val buffer = runCatching { c.getOutputBuffer(index) }.getOrNull() ?: return null
            val f = fmt ?: return null
            FrameImages.fromBuffer(buffer, bufferInfo, f, wantW, wantH)
        } catch (e: Throwable) {
            null
        }
    }

    /** Puts the decoder back at the first sample after a probe consumed it. */
    private fun rewind() {
        heldFrame?.let { if (!it.isRecycled) it.recycle() }
        heldFrame = null
        heldTimestampUs = -1L
        inputDone = false
        outputDone = false
        emptiesThisCall = 0
        runCatching { codec?.flush() }
        runCatching { extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
    }

    override fun close() {
        heldFrame?.let { if (!it.isRecycled) it.recycle() }
        heldFrame = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { extractor.release() }
    }

    companion object {
        private const val EMPTY_ABORT = 16

        /**
         * Opens a MediaCodec source only if it can actually produce a frame.
         * Creating a codec for an unsupported profile succeeds on some devices
         * and then fails at the first buffer, so we decode one frame as a test.
         */
        fun openIfUsable(file: File): CodecFrameSource? {
            val source = runCatching { CodecFrameSource(file) }
                .onFailure { Log.e("XGif", "codec create/configure failed: ${it.message}", it) }
                .getOrNull() ?: return null
            Log.d("XGif", "codec opened ${source.width}x${source.height} dur=${source.durationMs}")
            val probe = runCatching { source.frameAt(0L) }
                .onFailure { Log.e("XGif", "codec first frame threw: ${it.message}", it) }
                .getOrNull()
            if (probe == null) {
                Log.w("XGif", "codec produced no first frame")
                runCatching { source.close() }
                return null
            }
            Log.i("XGif", "codec probe frame ${probe.width}x${probe.height}")
            probe.recycle()
            source.rewind()
            return source
        }
    }
}
