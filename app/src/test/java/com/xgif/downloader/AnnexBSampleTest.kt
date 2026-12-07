package com.xgif.downloader

import com.xgif.downloader.core.Mp4SampleReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * Verifies the exact bytes we hand to MediaCodec. The decoder path is useless if
 * these are wrong, and a wrong Annex-B conversion looks identical to "unsupported
 * codec" from the outside.
 */
class AnnexBSampleTest {

    private fun resource(name: String): File {
        val s = javaClass.classLoader!!.getResourceAsStream(name)!!
        val t = File.createTempFile(name, ".mp4")
        s.use { i -> t.outputStream().use { o -> i.copyTo(o) } }
        return t
    }

    @Test
    fun firstSampleConvertsToValidAnnexB() {
        val file = resource("sample_gif_clip.mp4")
        val track = Mp4SampleReader.read(file)!!
        RandomAccessFile(file, "r").use { raf ->
            val sample = track.samples.first()
            val raw = ByteArray(sample.size)
            raf.seek(sample.offset)
            raf.readFully(raw)

            // Decode the length-prefixed NALs by hand and compare with the helper.
            val nals = mutableListOf<ByteArray>()
            var p = 0
            while (p + track.nalLengthSize <= raw.size) {
                var len = 0
                for (i in 0 until track.nalLengthSize) len = (len shl 8) or (raw[p + i].toInt() and 0xFF)
                p += track.nalLengthSize
                if (len <= 0 || p + len > raw.size) break
                nals += raw.copyOfRange(p, p + len)
                p += len
            }
            assertTrue("first sample must contain NAL units", nals.isNotEmpty())
            println("sample0: ${raw.size} bytes, ${nals.size} NALs, types=" +
                nals.map { it[0].toInt() and 0x1F })
            // A keyframe sample must start with an SPS or an IDR slice.
            val firstType = nals.first()[0].toInt() and 0x1F
            assertTrue("keyframe should begin with SPS(7) or IDR(5), got $firstType",
                firstType == 7 || firstType == 5)

            val annexB = Mp4SampleReader.toAnnexB(raw, track.nalLengthSize)
            // Every NAL must be preceded by a start code and appear intact.
            assertEquals("converted length must match NALs + start codes",
                nals.sumOf { it.size + 4 }, annexB.size)
            var q = 0
            for (nal in nals) {
                assertEquals("start code at $q", 1, annexB[q + 3].toInt())
                assertEquals("nal first byte", nal[0], annexB[q + 4])
                assertTrue("nal payload must be preserved",
                    annexB.copyOfRange(q + 4, q + 4 + nal.size).contentEquals(nal))
                q += 4 + nal.size
            }
            println("annexB: ${annexB.size} bytes, first 16 = " +
                annexB.take(16).joinToString(" ") { "%02x".format(it) })
        }
    }

    @Test
    fun parameterSetsAreValidAvcConfig() {
        val track = Mp4SampleReader.read(resource("sample_gif_clip.mp4"))!!
        assertEquals("SPS must start with NAL type 7", 7, track.sps[0].toInt() and 0x1F)
        assertEquals("PPS must start with NAL type 8", 8, track.pps[0].toInt() and 0x1F)
        val csd0 = Mp4SampleReader.annexB(listOf(track.sps))
        val csd1 = Mp4SampleReader.annexB(listOf(track.pps))
        assertEquals("csd-0 = 4 byte start code + SPS", track.sps.size + 4, csd0.size)
        assertEquals("csd-1 = 4 byte start code + PPS", track.pps.size + 4, csd1.size)
        assertEquals(0, csd0[0].toInt()); assertEquals(0, csd0[1].toInt())
        assertEquals(0, csd0[2].toInt()); assertEquals(1, csd0[3].toInt())
    }
}
