package com.xgif.downloader.core

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Frame source that reads the MP4 ourselves and feeds MediaCodec directly.
 *
 * This is the most robust path: it does not depend on the platform's
 * MediaExtractor understanding the file's container flavour, which is exactly
 * where some devices fall over (X's clips use `stco`+`ctts`+`edts` combinations
 * that a few extractor builds reject outright, reporting zero tracks).
 */
class ManualMp4FrameSource private constructor(
    private val track: Mp4SampleReader.VideoTrack,
    private val raf: RandomAccessFile,
    private val codec: MediaCodec,
) : GifConverter.FrameSource {

    private val bufferInfo = MediaCodec.BufferInfo()

    private var inputIndex = 0
    private var inputDone = false
    private var outputDone = false

    private var heldFrame: Bitmap? = null
    private var heldPtsUs = -1L

    /** Timestamp of the last queued sample, used for the EOS buffer. */
    private var lastPtsUs = 0L

    /** How many output buffers came back empty; surfaced in diagnostics. */
    private var emptyOutputs = 0

    /** Samples that could not fit in an input buffer (must stay at 0). */
    private var skippedSamples = 0

    /** GIF pixel size. 0 keeps the decoder's own dimensions. */
    private var wantW = 0
    private var wantH = 0

    /** Empty pictures in the current [frameAt] call. A stuck decoder bails out. */
    private var emptiesThisCall = 0

    override val name: String get() = "Mp4SampleReader+MediaCodec"
    override val width: Int get() = track.width
    override val height: Int get() = track.height
    override val durationMs: Long get() = track.durationMs
    override val frameRate: Double
        get() {
            if (track.samples.size < 2 || track.durationMs <= 0) return 0.0
            return track.samples.size * 1000.0 / track.durationMs
        }

    override fun frameAt(timeUs: Long, outWidth: Int, outHeight: Int): Bitmap? {
        wantW = outWidth
        wantH = outHeight
        emptiesThisCall = 0
        val held = heldFrame
        if (held != null && heldPtsUs >= timeUs) {
            heldFrame = null
            return held
        }
        held?.let {
            heldFrame = null
            it.recycle()
        }

        // Software decoders need real wall-clock time for the first frame, so
        // the budget decays from generous to tight as frames start flowing.
        var idleRounds = 0
        var iterations = 0
        while (!outputDone && iterations++ < 4000) {
            val progressed = feedInput()
            val decoded = drainUntil(timeUs)
            if (decoded != null) {
                idleRounds = 0
                return decoded
            }
            if (inputDone && outputDone) break
            if (progressed) {
                idleRounds = 0
            } else if (++idleRounds > IDLE_ROUND_LIMIT) {
                break
            }
        }
        return heldFrame.also { heldFrame = null }
    }

    /** Returns true when a buffer was actually queued. */
    private fun feedInput(): Boolean {
        if (inputDone) return false
        val index = codec.dequeueInputBuffer(5_000)
        if (index < 0) return false
        val buf: ByteBuffer = codec.getInputBuffer(index) ?: return false
        buf.clear()

        if (inputIndex >= track.samples.size) {
            codec.queueInputBuffer(index, 0, 0, lastPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
            return true
        }

        val sample = track.samples[inputIndex]
        val annexB = runCatching {
            Mp4SampleReader.readSampleAsAnnexB(raf, sample, track.nalLengthSize)
        }.getOrNull()

        if (annexB == null || annexB.isEmpty() || annexB.size > buf.remaining()) {
            // Never silently drop input: a skipped sample leaves the decoder with
            // nothing to produce, which looks identical to "cannot decode".
            skippedSamples++
            inputIndex++
            codec.queueInputBuffer(index, 0, 0, sample.ptsUs, 0)
            return true
        }
        buf.put(annexB)
        lastPtsUs = sample.ptsUs
        codec.queueInputBuffer(index, 0, annexB.size, sample.ptsUs, 0)
        inputIndex++
        return true
    }

    /** SPS and PPS as Annex-B, kept for callers that need the raw form. */
    private fun parameterSetsAnnexB(): ByteArray = Mp4SampleReader.annexB(listOf(track.sps, track.pps))

    private fun drainUntil(targetUs: Long): Bitmap? {
        var guard = 0
        while (guard++ < 400) {
            when (val index = codec.dequeueOutputBuffer(bufferInfo, 5_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return null
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> continue
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> continue
                in 0..Int.MAX_VALUE -> {
                    val eos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val pts = bufferInfo.presentationTimeUs
                    // Frames before the target are only a fallback for the end of
                    // the stream. While more samples are still queued, their
                    // pixels will not be used, so skip the YUV conversion.
                    val needPixels = bufferInfo.size > 0 &&
                        (pts >= targetUs || eos || inputIndex >= track.samples.size)
                    val bmp = if (needPixels) readOutput(index) else null
                    codec.releaseOutputBuffer(index, false)
                    if (bmp == null && needPixels) {
                        emptyOutputs++
                        if (++emptiesThisCall >= EMPTY_ABORT && heldFrame == null) {
                            outputDone = true
                            return null
                        }
                    }

                    if (bmp != null) {
                        if (pts >= targetUs) {
                            heldPtsUs = pts
                            return bmp
                        }
                        heldFrame?.recycle()
                        heldFrame = bmp
                        heldPtsUs = pts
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

    private fun readOutput(index: Int): Bitmap? {
        return try {
            val format = runCatching { codec.outputFormat }.getOrNull()
            val fullRange = FrameImages.isFullRange(format)
            val image = runCatching { codec.getOutputImage(index) }.getOrNull()
            if (image != null) {
                try {
                    val bmp = FrameImages.fromImage(image, wantW, wantH, fullRange)
                    if (bmp != null) return bmp
                    if (!loggedReject) {
                        loggedReject = true
                        val planes = image.planes.joinToString { "pix=${it.pixelStride} row=${it.rowStride}" }
                        Log.w(TAG, "image not converted format=${image.format} ${image.width}x${image.height} $planes")
                    }
                } finally {
                    image.close()
                }
            }
            val buffer = runCatching { codec.getOutputBuffer(index) }.getOrNull() ?: return null
            val fmt = format ?: return null
            val bmp = FrameImages.fromBuffer(buffer, bufferInfo, fmt, wantW, wantH)
            if (bmp == null && !loggedReject && bufferInfo.size > 0) {
                loggedReject = true
                val color = if (fmt.containsKey(MediaFormat.KEY_COLOR_FORMAT)) {
                    fmt.getInteger(MediaFormat.KEY_COLOR_FORMAT)
                } else {
                    -1
                }
                Log.w(TAG, "buffer not converted color=0x${color.toString(16)} size=${bufferInfo.size}")
            }
            bmp
        } catch (e: Throwable) {
            null
        }
    }

    override fun close() {
        heldFrame?.let { if (!it.isRecycled) it.recycle() }
        heldFrame = null
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { raf.close() }
    }

    companion object {
        private const val TAG = "XGif"
        private const val IDLE_ROUND_LIMIT = 400

        /** Pictures with no pixels before we decide this decoder will not produce any. */
        private const val EMPTY_ABORT = 16

        /**
         * Which component and which codec-config layout produced a frame on
         * this process. The next open tries that pair first instead of draining
         * every registered decoder again.
         */
        @Volatile private var preferredDecoder: String? = null
        @Volatile private var preferredMode: Int = 0
        @Volatile private var loggedReject = false

        /**
         * Tries every registered decoder for [mime] by name.
         *
         * Devices register several (a vendor hardware one plus Google's software
         * fallback) that disagree about which bitstreams they accept, so the
         * default choice is not always the one that works.
         */
        fun openWithAnyDecoder(file: File): ManualMp4FrameSource? {
            val track = Mp4SampleReader.read(file) ?: return null
            for (name in decoderNames(track.codecMime)) {
                val source = runCatching { openWithDecoder(file, track, name) }.getOrNull()
                if (source != null) {
                    Log.i(TAG, "decoder '$name' worked for ${file.name}")
                    return source
                }
            }
            return null
        }

        private fun decoderNames(mime: String): List<String> {
            val preferred = preferredDecoder
            val names = runCatching {
                android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                    .codecInfos
                    .filter { !it.isEncoder }
                    .filter { info -> info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
                    // The decoder that already produced a frame goes first.
                    // Software decoders stay last among the rest: slower, but
                    // more permissive, so hardware gets first refusal.
                    .sortedWith(compareBy({ it.name != preferred }, { it.isSoftwareOnly }))
                    .map { it.name }
            }.getOrDefault(emptyList())
            return names.distinct()
        }

        /**
         * Opens with one named decoder. Exposed for diagnostics so a probe can
         * report each decoder's individual verdict.
         */
        fun openWithDecoderForProbe(file: File, codecName: String): ManualMp4FrameSource? {
            val track = Mp4SampleReader.read(file) ?: return null
            return openWithDecoder(file, track, codecName)
        }

        private data class CsdMode(val avcC: Boolean, val flexible: Boolean)

        private val MODES = listOf(
            // avcC in csd-0 is what MediaExtractor hands the platform decoder.
            // A raw SPS there is not a configuration record (it does not start
            // with version 1), and both decoders on the reference emulator then
            // queue every sample and return empty pictures.
            CsdMode(avcC = true, flexible = true),
            CsdMode(avcC = true, flexible = false),
            CsdMode(avcC = false, flexible = false),
        )

        private fun openWithDecoder(
            file: File,
            track: Mp4SampleReader.VideoTrack,
            codecName: String,
        ): ManualMp4FrameSource? {
            val first = preferredMode.coerceIn(0, MODES.lastIndex)
            val order = listOf(MODES[first]) + MODES.filterIndexed { index, _ -> index != first }
            for (mode in order) {
                val source = start(file, track, codecName, mode) ?: continue
                val probe = runCatching { source.frameAt(0L) }.getOrNull()
                if (probe == null) {
                    Log.d(
                        TAG,
                        "decoder '$codecName' gave no frame avcC=${mode.avcC} flex=${mode.flexible} " +
                            "(emptyOut=${source.emptyOutputs} queued=${source.inputIndex}/${track.samples.size})",
                    )
                    runCatching { source.close() }
                    continue
                }
                // The probe consumed the first picture. Start a fresh codec so
                // sampling begins at frame 0 instead of frame 1. flush() is
                // unreliable on the software decoder this path has to live with.
                val width = probe.width
                val height = probe.height
                probe.recycle()
                runCatching { source.close() }
                val fresh = start(file, track, codecName, mode) ?: continue
                preferredDecoder = codecName
                preferredMode = MODES.indexOf(mode)
                Log.i(
                    TAG,
                    "decoder '$codecName' worked avcC=${mode.avcC} flex=${mode.flexible} ${width}x$height",
                )
                return fresh
            }
            return null
        }

        private fun start(
            file: File,
            track: Mp4SampleReader.VideoTrack,
            codecName: String,
            mode: CsdMode,
        ): ManualMp4FrameSource? {
            val raf = runCatching { RandomAccessFile(file, "r") }.getOrNull() ?: return null
            val format = buildFormat(track, mode)
            val codec = runCatching { MediaCodec.createByCodecName(codecName) }.getOrNull()
                ?: run {
                    runCatching { raf.close() }
                    return null
                }

            // No Surface: the decoder returns YUV through getOutputImage().
            // A Surface renders opaque buffers an ImageReader cannot read back
            // on the devices this path exists for.
            val started = runCatching {
                codec.configure(format, null, null, 0)
                codec.start()
                FrameImages.requestMaxThroughput(codec)
            }.onFailure {
                Log.d(TAG, "decoder '$codecName' configure failed: ${it.message}")
            }.isSuccess
            if (!started) {
                runCatching { codec.release() }
                runCatching { raf.close() }
                return null
            }
            return ManualMp4FrameSource(track, raf, codec)
        }

        private fun buildFormat(track: Mp4SampleReader.VideoTrack, mode: CsdMode): MediaFormat =
            MediaFormat.createVideoFormat(track.codecMime, track.width, track.height).apply {
                if (mode.avcC) {
                    setByteBuffer("csd-0", ByteBuffer.wrap(track.avcC))
                } else {
                    setByteBuffer("csd-0", ByteBuffer.wrap(track.sps))
                    setByteBuffer("csd-1", ByteBuffer.wrap(track.pps))
                }
                if (mode.flexible) {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                    )
                }
                val sps = track.sps
                if (sps.size >= 4) {
                    runCatching {
                        setInteger(MediaFormat.KEY_PROFILE, sps[1].toInt() and 0xFF)
                        setInteger(MediaFormat.KEY_LEVEL, sps[3].toInt() and 0xFF)
                    }
                }
                runCatching { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 512 * 1024) }
            }
    }
}
