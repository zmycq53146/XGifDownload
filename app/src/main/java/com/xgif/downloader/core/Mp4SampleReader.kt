package com.xgif.downloader.core

import java.io.File
import java.io.RandomAccessFile

/**
 * Minimal ISO-BMFF reader for H.264 MP4 files.
 *
 * Some devices' MediaExtractor cannot parse certain MP4 flavours that X serves
 * (seen on emulators: `tracks=0` even though the file is perfectly valid). Our
 * own parser sidesteps that entirely and hands samples straight to MediaCodec.
 *
 * Only what we need is implemented: track discovery, the avcC parameter sets,
 * and the sample table (sizes / offsets / timing / keyframes).
 */
object Mp4SampleReader {

    class VideoTrack(
        val width: Int,
        val height: Int,
        val timescale: Long,
        val durationMs: Long,
        val sps: ByteArray,
        val pps: ByteArray,
        val nalLengthSize: Int,
        /** AVCDecoderConfigurationRecord. This is what MediaCodec wants in `csd-0`. */
        val avcC: ByteArray,
        val samples: List<Sample>,
        val codecMime: String,
    )

    class Sample(
        val offset: Long,
        val size: Int,
        /** Presentation time in microseconds (decode time + composition offset). */
        val ptsUs: Long,
        val isKeyframe: Boolean,
    )

    fun read(file: File): VideoTrack? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val root = walk(raf, 0L, raf.length(), 0, 0)
            val moov = root.child("moov") ?: return null

            for (trak in moov.children.filter { it.type == "trak" }) {
                val track = readTrack(raf, trak) ?: continue
                if (track.samples.isNotEmpty()) return track
            }
            null
        }
    }.getOrNull()

    private fun readTrack(raf: RandomAccessFile, trak: Box): VideoTrack? {
        val mdia = trak.child("mdia") ?: return null
        val handler = mdia.child("hdlr")?.let { readHandler(raf, it) } ?: return null
        if (handler != "vide") return null

        val mdhd = mdia.child("mdhd") ?: return null
        val timescale = readTimescale(raf, mdhd)
        val minf = mdia.child("minf") ?: return null
        val stbl = minf.child("stbl") ?: return null

        val stsd = stbl.child("stsd") ?: return null
        val entry = readSampleEntry(raf, stsd) ?: return null

        val sizes = readSampleSizes(raf, stbl) ?: return null
        val chunkOffsets = readChunkOffsets(raf, stbl) ?: return null
        val stsc = readSampleToChunk(raf, stbl.child("stsc"))
        val decodeTimes = readDecodeTimes(raf, stbl.child("stts"), sizes.size)
        val composition = readCompositionOffsets(raf, stbl.child("ctts"), sizes.size)
        val keyframes = readKeyframes(raf, stbl.child("stss"), sizes.size)

        val offsets = expandChunkOffsets(sizes, chunkOffsets, stsc)

        val samples = ArrayList<Sample>(sizes.size)
        for (i in sizes.indices) {
            val dts = decodeTimes.getOrElse(i) { 0L }
            val cto = composition.getOrElse(i) { 0L }
            val ptsUs = if (timescale > 0) (dts + cto) * 1_000_000 / timescale else 0L
            samples += Sample(
                offset = offsets[i],
                size = sizes[i],
                ptsUs = ptsUs,
                isKeyframe = keyframes?.getOrNull(i) ?: (i == 0),
            )
        }
        if (samples.isEmpty()) return null

        val lastPts = samples.maxOf { it.ptsUs }
        // Prefer the container's declared duration: deriving it from sample PTS
        // loses accuracy when the sample table is compressed (one stts entry
        // covering many samples with a rounded average).
        val declaredMs = readDeclaredDurationMs(raf, mdhd)
        return VideoTrack(
            width = entry.width,
            height = entry.height,
            timescale = timescale,
            durationMs = if (declaredMs > 0) declaredMs else lastPts / 1000,
            sps = entry.sps ?: return null,
            pps = entry.pps ?: return null,
            nalLengthSize = entry.nalLengthSize,
            avcC = entry.avcC ?: return null,
            samples = samples,
            codecMime = entry.mime,
        )
    }

    // ---------------------------------------------------------------- boxes

    private class Box(val type: String, val bodyStart: Long, val bodyEnd: Long, val children: List<Box>) {
        fun child(type: String): Box? = children.firstOrNull { it.type == type }
    }

    private fun walk(raf: RandomAccessFile, start: Long, end: Long, depth: Int, budget: Int): Box {
        val children = ArrayList<Box>()
        if (depth > 12) return Box("root", start, end, children)

        var pos = start
        var boxes = 0
        while (pos + 8 <= end && boxes++ < 4096) {
            raf.seek(pos)
            var size = raf.readInt().toLong() and 0xFFFFFFFFL
            val type = readFourCC(raf)
            var header = 8L
            if (size == 1L) {
                if (pos + 16 > end) break
                size = raf.readLong()
                header = 16L
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < header || pos + size > end + 1) break

            val bodyStart = pos + header
            val bodyEnd = (pos + size).coerceAtMost(end)
            val nested = when (type) {
                "moov", "trak", "mdia", "minf", "stbl", "edts", "dinf" ->
                    walk(raf, bodyStart, bodyEnd, depth + 1, budget).children
                else -> emptyList()
            }
            children += Box(type, bodyStart, bodyEnd, nested)
            pos += size
        }
        // `budget` is only used to satisfy the signature; the loop guard above
        // already bounds the work.
        return Box("root", start, end, children).also { budget }
    }

    private fun readFourCC(raf: RandomAccessFile): String {
        val b = ByteArray(4)
        raf.readFully(b)
        return String(b, Charsets.ISO_8859_1)
    }

    private fun readHandler(raf: RandomAccessFile, box: Box): String? {
        if (box.bodyEnd - box.bodyStart < 12) return null
        raf.seek(box.bodyStart + 8)
        return readFourCC(raf)
    }

    private fun readTimescale(raf: RandomAccessFile, box: Box): Long {
        raf.seek(box.bodyStart)
        val version = raf.readUnsignedByte().toInt()
        raf.seek(box.bodyStart + if (version == 1) 20 else 12)
        return raf.readInt().toLong() and 0xFFFFFFFFL
    }

    /** mdhd duration field, converted to milliseconds. */
    private fun readDeclaredDurationMs(raf: RandomAccessFile, box: Box): Long {
        return runCatching {
            raf.seek(box.bodyStart)
            val version = raf.readUnsignedByte().toInt()
            raf.seek(box.bodyStart + if (version == 1) 20 else 12)
            val timescale = raf.readInt().toLong() and 0xFFFFFFFFL
            val duration = if (version == 1) raf.readLong() else raf.readInt().toLong() and 0xFFFFFFFFL
            if (timescale <= 0 || duration <= 0) 0L else duration * 1000 / timescale
        }.getOrDefault(0L)
    }

    // -------------------------------------------------- sample entries (avcC)

    private class SampleEntry(
        val width: Int,
        val height: Int,
        val mime: String,
        val sps: ByteArray?,
        val pps: ByteArray?,
        val nalLengthSize: Int,
        val avcC: ByteArray?,
    )

    private fun readSampleEntry(raf: RandomAccessFile, stsd: Box): SampleEntry? {
        raf.seek(stsd.bodyStart + 4)
        val count = raf.readInt()
        if (count <= 0) return null

        var p = stsd.bodyStart + 8
        var guard = 0
        while (p + 8 <= stsd.bodyEnd && guard++ < 32) {
            raf.seek(p)
            val size = raf.readInt().toLong() and 0xFFFFFFFFL
            val fourcc = readFourCC(raf)
            if (size < 8) return null
            if (fourcc in H264_ENTRIES || fourcc == "hvc1" || fourcc == "hev1") {
                // VisualSampleEntry: 6 reserved, 2 data_ref_index, 16 pre_defined,
                // 2 width, 2 height, 4 hres, 4 vres, 4 reserved, 2 frame_count,
                // 32 compressorname, 2 depth, 2 pre_defined = 78 bytes total.
                raf.seek(p + 8 + 24)
                val w = raf.readUnsignedShort()
                val h = raf.readUnsignedShort()

                var q = p + 8 + 78
                val entryEnd = (p + size).coerceAtMost(stsd.bodyEnd)
                while (q + 8 <= entryEnd) {
                    raf.seek(q)
                    val csize = raf.readInt().toLong() and 0xFFFFFFFFL
                    val ctype = readFourCC(raf)
                    if (csize < 8) break
                    if (ctype == "avcC") {
                        val len = (csize - 8).toInt().coerceAtMost((entryEnd - (q + 8)).toInt())
                        val avcC = ByteArray(len)
                        raf.readFully(avcC)
                        val cfg = parseAvcC(avcC) ?: return null
                        return SampleEntry(w, h, "video/avc", cfg.sps, cfg.pps, cfg.nalLengthSize, avcC)
                    }
                    q += csize
                }
                // AVC entry with no avcC: unreadable.
                return null
            }
            p += size
        }
        return null
    }

    private class AvcConfig(val sps: ByteArray, val pps: ByteArray, val nalLengthSize: Int)

    /** Parses AVCDecoderConfigurationRecord (ISO 14496-15, 5.3.3.1). */
    private fun parseAvcC(data: ByteArray): AvcConfig? {
        if (data.size < 7) return null
        val nalLengthSize = (data[4].toInt() and 0x03) + 1
        var p = 5
        val spsCount = data[p++].toInt() and 0x1F
        if (spsCount < 1) return null
        var sps: ByteArray? = null
        repeat(spsCount) {
            if (p + 2 > data.size) return null
            val len = ((data[p].toInt() and 0xFF) shl 8) or (data[p + 1].toInt() and 0xFF)
            p += 2
            if (p + len > data.size) return null
            if (sps == null) sps = data.copyOfRange(p, p + len)
            p += len
        }
        if (p >= data.size) return null
        val ppsCount = data[p++].toInt() and 0xFF
        if (ppsCount < 1) return null
        var pps: ByteArray? = null
        repeat(ppsCount) {
            if (p + 2 > data.size) return null
            val len = ((data[p].toInt() and 0xFF) shl 8) or (data[p + 1].toInt() and 0xFF)
            p += 2
            if (p + len > data.size) return null
            if (pps == null) pps = data.copyOfRange(p, p + len)
            p += len
        }
        val s = sps ?: return null
        val q = pps ?: return null
        return AvcConfig(s, q, nalLengthSize)
    }

    // ------------------------------------------------------- sample tables

    private fun readSampleSizes(raf: RandomAccessFile, stbl: Box): IntArray? {
        stbl.child("stsz")?.let { box ->
            raf.seek(box.bodyStart + 4)
            val fixed = raf.readInt()
            val count = raf.readInt()
            if (count < 0 || count > 2_000_000) return null
            if (fixed > 0) return IntArray(count) { fixed }
            val sizes = IntArray(count)
            for (i in 0 until count) sizes[i] = raf.readInt()
            return sizes
        }
        stbl.child("stz2")?.let { box ->
            raf.seek(box.bodyStart + 4)
            raf.readInt()
            val fieldSize = raf.readUnsignedByte().toInt()
            val count = raf.readInt()
            if (count < 0 || count > 2_000_000) return null
            val sizes = IntArray(count)
            when (fieldSize) {
                4 -> {
                    var i = 0
                    while (i < count) {
                        val b = raf.readUnsignedByte()
                        sizes[i++] = (b shr 4) and 0x0F
                        if (i < count) sizes[i++] = b and 0x0F
                    }
                }
                8 -> for (i in 0 until count) sizes[i] = raf.readUnsignedByte()
                16 -> for (i in 0 until count) sizes[i] = raf.readUnsignedShort()
                else -> return null
            }
            return sizes
        }
        return null
    }

    private fun readChunkOffsets(raf: RandomAccessFile, stbl: Box): LongArray? {
        stbl.child("stco")?.let { box ->
            raf.seek(box.bodyStart + 4)
            val n = raf.readInt()
            if (n < 0 || n > 2_000_000) return null
            return LongArray(n) { raf.readInt().toLong() and 0xFFFFFFFFL }
        }
        stbl.child("co64")?.let { box ->
            raf.seek(box.bodyStart + 4)
            val n = raf.readInt()
            if (n < 0 || n > 2_000_000) return null
            return LongArray(n) { raf.readLong() }
        }
        return null
    }

    private fun readSampleToChunk(raf: RandomAccessFile, box: Box?): List<Pair<Long, Int>> {
        if (box == null) return emptyList()
        raf.seek(box.bodyStart + 4)
        val n = raf.readInt()
        if (n < 0 || n > 100_000) return emptyList()
        return List(n) {
            val first = raf.readInt().toLong() and 0xFFFFFFFFL
            val spc = raf.readInt()
            raf.readInt()
            first to spc
        }
    }

    /** Per-sample decode time in the track timescale. */
    private fun readDecodeTimes(raf: RandomAccessFile, box: Box?, sampleCount: Int): LongArray {
        if (box == null) return LongArray(0)
        raf.seek(box.bodyStart + 4)
        val entries = raf.readInt()
        if (entries < 0 || entries > 500_000) return LongArray(0)
        val times = LongArray(sampleCount)
        var index = 0
        var cursor = 0L
        for (e in 0 until entries) {
            if (index >= sampleCount) break
            val count = raf.readInt()
            val delta = raf.readInt().toLong() and 0xFFFFFFFFL
            repeat(count) {
                if (index < sampleCount) times[index++] = cursor
                cursor += delta
            }
        }
        return times
    }

    /** Per-sample composition offset (ctts), for streams with B-frames. */
    private fun readCompositionOffsets(raf: RandomAccessFile, box: Box?, sampleCount: Int): LongArray {
        if (box == null) return LongArray(0)
        raf.seek(box.bodyStart)
        val version = raf.readUnsignedByte().toInt()
        raf.seek(box.bodyStart + 4)
        val entries = raf.readInt()
        if (entries < 0 || entries > 500_000) return LongArray(0)
        val offsets = LongArray(sampleCount)
        var index = 0
        for (e in 0 until entries) {
            if (index >= sampleCount) break
            val count = raf.readInt()
            val offset = if (version == 1) raf.readInt().toLong() else raf.readInt().toLong() and 0xFFFFFFFFL
            repeat(count) {
                if (index < sampleCount) offsets[index++] = offset
            }
        }
        return offsets
    }

    private fun readKeyframes(raf: RandomAccessFile, box: Box?, sampleCount: Int): BooleanArray? {
        if (box == null) return null
        raf.seek(box.bodyStart + 4)
        val n = raf.readInt()
        if (n < 0 || n > 2_000_000) return null
        val flags = BooleanArray(sampleCount)
        for (i in 0 until n) {
            val idx = raf.readInt() - 1
            if (idx in flags.indices) flags[idx] = true
        }
        return flags
    }

    private fun expandChunkOffsets(
        sizes: IntArray,
        chunkOffsets: LongArray,
        stsc: List<Pair<Long, Int>>,
    ): LongArray {
        val offsets = LongArray(sizes.size)
        var sample = 0
        for ((chunkIndex, chunkOffset) in chunkOffsets.withIndex()) {
            var perChunk = 1
            if (stsc.isNotEmpty()) {
                perChunk = stsc.first().second
                for ((first, spc) in stsc) {
                    if (chunkIndex + 1 >= first) perChunk = spc else break
                }
            }
            var offset = chunkOffset
            for (i in 0 until perChunk) {
                if (sample >= sizes.size) break
                offsets[sample] = offset
                offset += sizes[sample]
                sample++
            }
            if (sample >= sizes.size) break
        }
        return offsets
    }

    private val H264_ENTRIES = setOf("avc1", "avc3")

    /**
     * Reads one sample and converts its length-prefixed NAL units to Annex-B,
     * which is what MediaCodec expects when fed raw input buffers.
     */
    fun readSampleAsAnnexB(raf: RandomAccessFile, sample: Sample, nalLengthSize: Int): ByteArray {
        raf.seek(sample.offset)
        val raw = ByteArray(sample.size)
        raf.readFully(raw)
        return toAnnexB(raw, nalLengthSize)
    }

    fun toAnnexB(sample: ByteArray, nalLengthSize: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(sample.size + 64)
        var p = 0
        while (p + nalLengthSize <= sample.size) {
            var len = 0
            for (i in 0 until nalLengthSize) {
                len = (len shl 8) or (sample[p + i].toInt() and 0xFF)
            }
            p += nalLengthSize
            if (len <= 0 || p + len > sample.size) break
            out.write(0); out.write(0); out.write(0); out.write(1)
            out.write(sample, p, len)
            p += len
        }
        return out.toByteArray()
    }

    /** Joins raw NAL units with 4-byte Annex-B start codes. */
    fun annexB(nals: List<ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (nal in nals) {
            out.write(0); out.write(0); out.write(0); out.write(1)
            out.write(nal)
        }
        return out.toByteArray()
    }
}
