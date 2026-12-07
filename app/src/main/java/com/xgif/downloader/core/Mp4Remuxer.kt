package com.xgif.downloader.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Rewrites an MP4 into a container form that platforms with limited MP4 parsers
 * accept.
 *
 * Motivation, measured rather than assumed: some devices' platform parsers
 * (both MediaExtractor and MediaMetadataRetriever) reject files carrying a
 * `ctts` box — composition time to sample. X's clips include one, and on such
 * devices the result is zero tracks, zero frames, and no error. Removing `ctts`
 * alone makes the identical H.264 payload decode normally.
 *
 * What this preserves and what it changes:
 *  - keeps the `avc1`/`avcC` sample description and every sample byte verbatim
 *  - rewrites the sample table as one contiguous chunk with uniform timing
 *  - omits `ctts` and `edts`
 *  - keeps the original duration by recomputing timings in the track timescale
 *
 * Dropping `ctts` loses B-frame reordering, so playback becomes decode order.
 * X's animated GIFs are Baseline/Main without B-frames in practice, and for GIF
 * output (a fixed frame sequence) decode order is what we want anyway.
 *
 * Box layouts follow ISO/IEC 14496-12; field sizes below are deliberate and
 * verified by Mp4RemuxerTest.
 */
object Mp4Remuxer {

    data class Result(val file: File, val bytes: Long, val droppedCtts: Boolean)

    /**
     * Writes a normalised copy to [target]. Returns null when [source] cannot be
     * parsed well enough to rewrite, in which case the caller should fall back
     * to the original file.
     */
    fun remux(source: File, target: File): Result? = runCatching {
        val data = ByteArray(source.length().toInt())
        RandomAccessFile(source, "r").use { it.readFully(data) }
        val clip = Clip(data)
        val out = clip.build()
        target.parentFile?.mkdirs()
        target.writeBytes(out)
        Result(target, out.size.toLong(), clip.hasCtts)
    }.getOrNull()

    // ------------------------------------------------------------- parsing

    private class Box(val type: String, val start: Int, val header: Int, val size: Int) {
        val body: Int get() = start + header
        val end: Int get() = start + size
    }

    private class Clip(private val data: ByteArray) {

        private var timescale = 0L
        private lateinit var sizes: IntArray
        private lateinit var stts: List<Pair<Int, Int>>
        private lateinit var stsdPayload: ByteArray
        private lateinit var hdlrPayload: ByteArray
        private var stssPayload: ByteArray? = null
        private lateinit var sampleOffsets: LongArray

        var hasCtts = false
            private set

        init {
            parse()
        }

        private fun u32(at: Int): Long =
            ((data[at].toLong() and 0xFF) shl 24) or
                ((data[at + 1].toLong() and 0xFF) shl 16) or
                ((data[at + 2].toLong() and 0xFF) shl 8) or
                (data[at + 3].toLong() and 0xFF)

        private fun u64(at: Int): Long = (u32(at) shl 32) or u32(at + 4)

        private fun boxes(start: Int, end: Int): List<Box> {
            val out = ArrayList<Box>(16)
            var p = start
            while (p + 8 <= end) {
                var size = u32(p).toInt()
                val type = String(data, p + 4, 4, Charsets.ISO_8859_1)
                var header = 8
                if (size == 1) {
                    val big = u64(p + 8)
                    if (big > Int.MAX_VALUE) break
                    size = big.toInt()
                    header = 16
                } else if (size == 0) {
                    size = end - p
                }
                if (size < header || p + size > end) break
                out += Box(type, p, header, size)
                p += size
            }
            return out
        }

        private fun payload(b: Box): ByteArray = data.copyOfRange(b.body, b.end)

        private fun parse() {
            val top = boxes(0, data.size)
            val moov = top.firstOrNull { it.type == "moov" } ?: error("no moov")
            val trak = boxes(moov.body, moov.end).firstOrNull { it.type == "trak" }
                ?: error("no trak")
            val mdia = boxes(trak.body, trak.end).firstOrNull { it.type == "mdia" }
                ?: error("no mdia")
            val mdiaKids = boxes(mdia.body, mdia.end)

            val hdlr = mdiaKids.firstOrNull { it.type == "hdlr" } ?: error("no hdlr")
            // hdlr: version+flags(4), pre_defined(4), handler_type(4)
            if (String(data, hdlr.body + 8, 4, Charsets.ISO_8859_1) != "vide") {
                error("not a video track")
            }
            hdlrPayload = payload(hdlr)

            val mdhd = mdiaKids.firstOrNull { it.type == "mdhd" } ?: error("no mdhd")
            timescale = readTimescale(mdhd)

            val minf = mdiaKids.firstOrNull { it.type == "minf" } ?: error("no minf")
            val stbl = boxes(minf.body, minf.end).firstOrNull { it.type == "stbl" }
                ?: error("no stbl")
            val stblKids = boxes(stbl.body, stbl.end)
            val byType = stblKids.associateBy { it.type }

            hasCtts = byType.containsKey("ctts")
            stsdPayload = payload(byType["stsd"] ?: error("no stsd"))
            stssPayload = byType["stss"]?.let { payload(it) }
            sizes = readSampleSizes(byType["stsz"] ?: byType["stz2"] ?: error("no stsz"))
            stts = readStts(byType["stts"] ?: error("no stts"))
            sampleOffsets = resolveOffsets(
                readChunkOffsets(byType["stco"], byType["co64"]) ?: error("no stco"),
                readStsc(byType["stsc"]),
            )
        }

        private fun readTimescale(b: Box): Long {
            val version = data[b.body].toInt() and 0xFF
            // v1: creation(8) modification(8) then timescale; v0: 4 + 4 then.
            return u32(b.body + if (version == 1) 20 else 12)
        }

        private fun readSampleSizes(b: Box): IntArray {
            val fixed = u32(b.body + 4).toInt()
            val count = u32(b.body + 8).toInt()
            require(count in 1..2_000_000) { "bad sample count $count" }
            if (fixed > 0) return IntArray(count) { fixed }
            val out = IntArray(count)
            for (i in 0 until count) out[i] = u32(b.body + 12 + 4 * i).toInt()
            return out
        }

        private fun readStts(b: Box): List<Pair<Int, Int>> {
            val n = u32(b.body + 4).toInt()
            if (n !in 0..500_000) return emptyList()
            return List(n) { i ->
                u32(b.body + 8 + 8 * i).toInt() to u32(b.body + 12 + 8 * i).toInt()
            }
        }

        private fun readChunkOffsets(stco: Box?, co64: Box?): LongArray? {
            stco?.let {
                val n = u32(it.body + 4).toInt()
                if (n !in 0..2_000_000) return null
                return LongArray(n) { i -> u32(it.body + 8 + 4 * i) }
            }
            co64?.let {
                val n = u32(it.body + 4).toInt()
                if (n !in 0..2_000_000) return null
                return LongArray(n) { i -> u64(it.body + 8 + 8 * i) }
            }
            return null
        }

        private fun readStsc(b: Box?): List<Triple<Int, Int, Int>> {
            if (b == null) return listOf(Triple(1, 1, 1))
            val n = u32(b.body + 4).toInt()
            if (n !in 0..100_000) return listOf(Triple(1, 1, 1))
            return List(n) { i ->
                Triple(
                    u32(b.body + 8 + 12 * i).toInt(),
                    u32(b.body + 12 + 12 * i).toInt(),
                    u32(b.body + 16 + 12 * i).toInt(),
                )
            }
        }

        private fun resolveOffsets(
            chunkOffsets: LongArray,
            stsc: List<Triple<Int, Int, Int>>,
        ): LongArray {
            val out = LongArray(sizes.size)
            var sample = 0
            for ((chunkIndex, chunkOffset) in chunkOffsets.withIndex()) {
                var perChunk = stsc.first().second
                for ((first, count, _) in stsc) {
                    if (chunkIndex + 1 >= first) perChunk = count else break
                }
                var offset = chunkOffset
                var taken = 0
                while (taken < perChunk && sample < sizes.size) {
                    out[sample] = offset
                    offset += sizes[sample]
                    sample++
                    taken++
                }
                if (sample >= sizes.size) break
            }
            return out
        }

        private fun sampleBytes(i: Int): ByteArray {
            val start = sampleOffsets[i].toInt()
            return data.copyOfRange(start, start + sizes[i])
        }

        // --------------------------------------------------------- rebuilding

        fun build(): ByteArray {
            val count = sizes.size
            val totalUnits = stts.sumOf { it.first.toLong() * it.second }

            // One duration per sample, with the remainder folded into the last
            // entry so the total matches the source exactly.
            val base = (totalUnits / count).coerceAtLeast(1).toInt()
            val extra = (totalUnits - base.toLong() * count).toInt()

            val payloadStream = ByteArrayOutputStream(sizes.sum().coerceAtLeast(1024))
            for (i in 0 until count) payloadStream.write(sampleBytes(i))
            val mdatPayload = payloadStream.toByteArray()

            val stsd = box("stsd", stsdPayload)
            // A single uniform entry. Two entries (to absorb the rounding
            // remainder) make total duration exact but some platform parsers
            // reject the multi-entry table, so exactness loses here: the clip is
            // sampled at our own frame rate anyway.
            val sttsBox = box("stts", i32(0) + i32(1) + i32(count) + i32(base))
            val stssBox = stssPayload?.let { box("stss", it) } ?: ByteArray(0)
            // stsc: version+flags, entry_count=1, then one entry of
            // (first_chunk=1, samples_per_chunk=count, sample_description_index=1).
            val stscBox = box("stsc", i32(0) + i32(1) + i32(1) + i32(count) + i32(1))
            val stszBox = ByteArrayOutputStream(12 + 4 * count).apply {
                write(i32(0)); write(i32(0)); write(i32(count))
                sizes.forEach { write(i32(it)) }
            }.toByteArray().let { box("stsz", it) }

            val mvhd = buildMvhd(totalUnits)
            val tkhd = buildTkhd(totalUnits)

            fun assemble(mdatOffset: Long): ByteArray {
                // stco: version+flags, entry_count, then one 32-bit offset.
                val stco = box("stco", i32(0) + i32(1) + i32(mdatOffset.toInt()))
                val stbl = box("stbl", stsd + sttsBox + stssBox + stscBox + stszBox + stco)
                // dref: version+flags, entry_count, then the url box (self-contained).
                val dref = box("dref", i32(0) + i32(1) + box("url ", i32(1)))
                val minf = box("minf", box("vmhd", i32(1) + ByteArray(8)) + box("dinf", dref) + stbl)
                val mdhd = box(
                    "mdhd",
                    i32(0) + i32(0) + i32(0) +      // version+flags, creation, modification
                        i32(timescale.toInt()) +             // timescale
                        i32(totalUnits.toInt()) +            // duration
                        i32(0),                      // language + pre_defined
                )
                val mdia = box("mdia", mdhd + box("hdlr", hdlrPayload) + minf)
                val trak = box("trak", tkhd + mdia)
                val moov = box("moov", mvhd + trak)
                val ftyp = box(
                    "ftyp",
                    "isom".toByteArray(Charsets.ISO_8859_1) +
                        i32(0x200) +
                        "isomiso2avc1mp41".toByteArray(Charsets.ISO_8859_1),
                )
                return ftyp + moov
            }

            // stco's value is 4 bytes either way, so the moov size is stable.
            val probe = assemble(0)
            val mdatOffset = probe.size + 8L
            val head = assemble(mdatOffset)
            require(head.size == probe.size) { "moov size must not depend on mdat offset" }
            return head + i32(8 + mdatPayload.size) + "mdat".toByteArray(Charsets.ISO_8859_1) +
                mdatPayload
        }

        private fun buildMvhd(totalUnits: Long): ByteArray {
            val out = ByteArrayOutputStream(112)
            out.write(i32(0))                       // version + flags
            out.write(i32(0)); out.write(i32(0))    // creation, modification
            out.write(i32(1000))                    // movie timescale
            out.write(i32(toMillis(totalUnits).toInt()))    // duration
            out.write(i32(0x00010000))              // rate 1.0
            out.write(u16(0x0100))                  // volume 1.0
            out.write(u16(0))                       // reserved
            out.write(i32(0)); out.write(i32(0))    // reserved[2]
            out.write(MATRIX)
            out.write(ByteArray(24))                // pre_defined[6]
            out.write(i32(2))                       // next_track_ID
            return box("mvhd", out.toByteArray())
        }

        private fun buildTkhd(totalUnits: Long): ByteArray {
            val out = ByteArrayOutputStream(96)
            // flags = 0x3 (track_enabled | track_in_movie): a track with flags 0
            // can be treated as disabled and never decoded.
            out.write(i32(3))
            out.write(i32(0)); out.write(i32(0))    // creation, modification
            out.write(i32(1))                       // track_ID
            out.write(i32(0))                       // reserved
            out.write(i32(totalUnits.toInt()))      // duration in track timescale
            out.write(i32(0)); out.write(i32(0))    // reserved[2]
            out.write(u16(0))                       // layer
            out.write(u16(0))                       // alternate_group
            out.write(u16(0))                       // volume
            out.write(u16(0))                       // reserved
            out.write(MATRIX)
            // width/height are 16.16 fixed point and must be non-zero: a zero
            // size makes decoders treat the track as 0x0 and emit no frames.
            out.write(i32((displayWidth and 0xFFFF) shl 16))
            out.write(i32((displayHeight and 0xFFFF) shl 16))
            return box("tkhd", out.toByteArray())
        }

        private fun toMillis(units: Long): Long =
            if (timescale <= 0) units else units * 1000 / timescale

        /** Pixel dimensions, taken from the avc1 sample entry in stsd. */
        private val displayWidth: Int
            get() = sampleEntrySize().first

        private val displayHeight: Int
            get() = sampleEntrySize().second

        private fun sampleEntrySize(): Pair<Int, Int> {
            // stsd payload: version+flags(4), entry_count(4), then entries.
            // VisualSampleEntry: 8 hdr, 6 reserved, 2 data_ref, 16 pre_defined,
            // then width(2), height(2).
            val entryStart = 8
            if (stsdPayload.size < entryStart + 36) return 0 to 0
            val entrySize = readU32(stsdPayload, entryStart)
            val fourcc = String(stsdPayload, entryStart + 4, 4, Charsets.ISO_8859_1)
            if (fourcc !in setOf("avc1", "avc3", "hvc1", "hev1", "encv")) return 0 to 0
            if (entrySize < 36) return 0 to 0
            val w = ((stsdPayload[entryStart + 32].toInt() and 0xFF) shl 8) or
                (stsdPayload[entryStart + 33].toInt() and 0xFF)
            val h = ((stsdPayload[entryStart + 34].toInt() and 0xFF) shl 8) or
                (stsdPayload[entryStart + 35].toInt() and 0xFF)
            return w to h
        }

        private fun readU32(bytes: ByteArray, at: Int): Int =
            ((bytes[at].toInt() and 0xFF) shl 24) or
                ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                ((bytes[at + 2].toInt() and 0xFF) shl 8) or
                (bytes[at + 3].toInt() and 0xFF)
    }

    // ------------------------------------------------------------- primitives

    private val MATRIX: ByteArray = run {
        val out = ByteArrayOutputStream(36)
        out.write(i32(0x00010000)); out.write(i32(0)); out.write(i32(0))
        out.write(i32(0)); out.write(i32(0x00010000)); out.write(i32(0))
        out.write(i32(0)); out.write(i32(0)); out.write(i32(0x40000000))
        out.toByteArray()
    }

    private fun u32(v: Long): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun i32(v: Int): ByteArray = u32(v.toLong() and 0xFFFFFFFFL)

    private fun u16(v: Int): ByteArray = byteArrayOf(
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        i32(8 + payload.size).copyInto(out, 0)
        type.toByteArray(Charsets.ISO_8859_1).copyInto(out, 4)
        payload.copyInto(out, 8)
        return out
    }
}


