package com.xgif.downloader.core

import java.io.File
import java.io.RandomAccessFile

/**
 * Tiny ISO-BMFF (MP4) reader. We only need enough to describe the source clip
 * in the UI: pixel size, duration and frame rate.
 *
 * Dependency-free on purpose so it runs (and is tested) on the plain JVM.
 */
data class Mp4Info(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frameRate: Double,
    val hasVideo: Boolean,
)

object Mp4Parser {

    private const val MAX_DEPTH = 12
    private const val MAX_BOXES = 4096

    private val VISUAL_SAMPLE_ENTRIES = setOf(
        "avc1", "avc3", "hvc1", "hev1", "vp08", "vp09", "av01", "mp4v", "encv", "s263",
    )

    /** Container boxes we recurse into, mapped to nothing — we inspect children. */
    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf")

    private class Track {
        var handler: String? = null
        var width = 0
        var height = 0
        var timescale = 0L
        var sampleCount = 0L
        var totalDelta = 0L
        var durationMs = 0L

        val fps: Double
            get() {
                if (timescale <= 0 || totalDelta <= 0 || sampleCount <= 0) return 0.0
                val seconds = totalDelta.toDouble() / timescale.toDouble()
                if (seconds <= 0.0) return 0.0
                return sampleCount / seconds
            }

        val isVideo: Boolean get() = handler == "vide" && width > 0 && height > 0
    }

    private class State {
        var movieTimescale = 0L
        var movieDuration = 0L
        val tracks = mutableListOf<Track>()
        var boxes = 0
        var truncated = false
    }

    fun parse(file: File): Mp4Info? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val state = State()
            walk(raf, 0L, raf.length(), 0, state)
            build(state)
        }
    }.getOrNull()

    fun parse(bytes: ByteArray): Mp4Info? = runCatching {
        val tmp = File.createTempFile("mp4probe", ".mp4")
        try {
            tmp.writeBytes(bytes)
            parse(tmp)
        } finally {
            tmp.delete()
        }
    }.getOrNull()

    private fun build(state: State): Mp4Info? {
        val video = state.tracks.firstOrNull { it.isVideo }
        val hasVideo = video != null || state.tracks.any { it.handler == "vide" }
        if (!hasVideo) return null
        if (video == null) return Mp4Info(0, 0, 0, 0.0, false)

        val durationMs = when {
            video.durationMs > 0 -> video.durationMs
            video.timescale > 0 && video.totalDelta > 0 ->
                video.totalDelta * 1000 / video.timescale
            state.movieTimescale > 0 && state.movieDuration > 0 ->
                state.movieDuration * 1000 / state.movieTimescale
            else -> 0L
        }
        return Mp4Info(
            width = video.width,
            height = video.height,
            durationMs = durationMs,
            frameRate = roundFps(video.fps),
            hasVideo = true,
        )
    }

    /** Iterates the boxes in [start, end) and dispatches by type. */
    private fun walk(raf: RandomAccessFile, start: Long, end: Long, depth: Int, state: State) {
        if (depth > MAX_DEPTH) return
        var pos = start
        while (pos + 8 <= end) {
            if (++state.boxes > MAX_BOXES) { state.truncated = true; return }

            raf.seek(pos)
            var size = raf.readInt().toLong() and 0xFFFFFFFFL
            val type = readFourCC(raf)
            var headerLen = 8L
            if (size == 1L) {
                if (pos + 16 > end) return
                size = raf.readLong()
                headerLen = 16L
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < headerLen || pos + size > end + 1) return

            val bodyStart = pos + headerLen
            val bodyEnd = (pos + size).coerceAtMost(end)

            when {
                type == "mvhd" -> readMvhd(raf, bodyStart, bodyEnd, state)
                type == "mdhd" -> {
                    val track = currentTrack(state)
                    if (track != null) readMdhd(raf, bodyStart, bodyEnd, track)
                }
                type == "hdlr" -> {
                    val track = currentTrack(state)
                    if (track != null) readHdlr(raf, bodyStart, bodyEnd, track)
                }
                type == "stsd" -> {
                    val track = currentTrack(state)
                    if (track != null) readStsd(raf, bodyStart, bodyEnd, track)
                }
                type == "stts" -> {
                    val track = currentTrack(state)
                    if (track != null) readStts(raf, bodyStart, bodyEnd, track)
                }
                type == "tkhd" -> {
                    val track = currentTrack(state)
                    if (track != null) readTkhdDuration(raf, bodyStart, bodyEnd, track)
                }
                type == "trak" -> {
                    state.tracks += Track()
                    walk(raf, bodyStart, bodyEnd, depth + 1, state)
                }
                type in CONTAINERS -> walk(raf, bodyStart, bodyEnd, depth + 1, state)
            }
            pos += size
        }
    }

    private fun currentTrack(state: State): Track? = state.tracks.lastOrNull()

    private fun readMvhd(raf: RandomAccessFile, start: Long, end: Long, state: State) {
        if (end - start < 24) return
        raf.seek(start)
        val version = raf.readUnsignedByte().toInt()
        raf.skipBytes(3)
        if (version == 1) {
            if (end - start < 36) return
            raf.skipBytes(16)
            state.movieTimescale = raf.readInt().toLong() and 0xFFFFFFFFL
            state.movieDuration = raf.readLong()
        } else {
            raf.skipBytes(8)
            state.movieTimescale = raf.readInt().toLong() and 0xFFFFFFFFL
            state.movieDuration = raf.readInt().toLong() and 0xFFFFFFFFL
        }
    }

    private fun readMdhd(raf: RandomAccessFile, start: Long, end: Long, track: Track) {
        if (end - start < 24) return
        raf.seek(start)
        val version = raf.readUnsignedByte().toInt()
        raf.skipBytes(3)
        if (version == 1) {
            if (end - start < 44) return
            raf.skipBytes(16)
            track.timescale = raf.readInt().toLong() and 0xFFFFFFFFL
            track.durationMs = run {
                val d = raf.readLong()
                if (track.timescale > 0) d * 1000 / track.timescale else 0L
            }
        } else {
            raf.skipBytes(8)
            track.timescale = raf.readInt().toLong() and 0xFFFFFFFFL
            track.durationMs = run {
                val d = raf.readInt().toLong() and 0xFFFFFFFFL
                if (track.timescale > 0) d * 1000 / track.timescale else 0L
            }
        }
    }

    private fun readHdlr(raf: RandomAccessFile, start: Long, end: Long, track: Track) {
        if (end - start < 12) return
        raf.seek(start)
        raf.skipBytes(8) // version+flags, pre_defined
        track.handler = readFourCC(raf)
    }

    private fun readTkhdDuration(raf: RandomAccessFile, start: Long, end: Long, track: Track) {
        if (end - start < 24) return
        raf.seek(start)
        val version = raf.readUnsignedByte().toInt()
        raf.skipBytes(3)
        if (version == 1) {
            if (end - start < 36) return
            raf.skipBytes(16)
            val d = raf.readLong()
            if (track.durationMs == 0L && track.timescale > 0) {
                track.durationMs = d * 1000 / track.timescale
            }
        }
    }

    private fun readStsd(raf: RandomAccessFile, start: Long, end: Long, track: Track) {
        if (end - start < 16) return
        raf.seek(start)
        raf.skipBytes(4) // version + flags
        val entryCount = raf.readInt()
        if (entryCount <= 0) return

        var p = start + 8
        var guard = 0
        while (p + 8 <= end && guard++ < 64) {
            raf.seek(p)
            val entrySize = raf.readInt().toLong() and 0xFFFFFFFFL
            val fourcc = readFourCC(raf)
            if (entrySize < 8) return
            if (fourcc in VISUAL_SAMPLE_ENTRIES && entrySize >= 36 && p + 36 <= end) {
                // VisualSampleEntry layout:
                // 8 hdr | 6 reserved | 2 data_reference_index | 2 pre_defined |
                // 2 reserved | 3*4 pre_defined | 2 width | 2 height
                raf.seek(p + 8 + 6 + 2 + 16)
                track.width = raf.readUnsignedShort()
                track.height = raf.readUnsignedShort()
                return
            }
            p += entrySize
        }
    }

    private fun readStts(raf: RandomAccessFile, start: Long, end: Long, track: Track) {
        if (end - start < 8) return
        raf.seek(start)
        raf.skipBytes(4) // version + flags
        val entries = raf.readInt()
        if (entries <= 0 || entries > 500_000) return
        var i = 0
        while (i < entries && raf.filePointer + 8 <= end) {
            val count = raf.readInt().toLong() and 0xFFFFFFFFL
            val delta = raf.readInt().toLong() and 0xFFFFFFFFL
            track.sampleCount += count
            track.totalDelta += count * delta
            i++
        }
    }

    private fun roundFps(fps: Double): Double {
        if (fps <= 0.0) return 0.0
        val common = doubleArrayOf(5.0, 6.0, 8.0, 10.0, 12.0, 15.0, 20.0, 24.0, 25.0, 30.0, 48.0, 50.0, 60.0)
        val nearest = common.minOf { kotlin.math.abs(it - fps) }
        return if (nearest >= fps / 2) {
            val chosen = common.first { kotlin.math.abs(it - fps) == nearest }
            if (kotlin.math.abs(chosen - fps) / fps < 0.12) chosen else fps
        } else fps
    }

    private fun readFourCC(raf: RandomAccessFile): String {
        val b = ByteArray(4)
        raf.readFully(b)
        return String(b, Charsets.ISO_8859_1)
    }
}
