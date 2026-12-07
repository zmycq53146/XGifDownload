package com.xgif.downloader

import com.xgif.downloader.core.Mp4Remuxer
import com.xgif.downloader.core.Mp4SampleReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies the container normaliser.
 *
 * Context: some platform MP4 parsers reject files containing a `ctts` box and
 * report zero tracks, so the app rewrites the container before decoding. That
 * rewrite must not disturb the H.264 payload — these tests check the container
 * shape *and* that every sample survives byte-for-byte.
 */
class Mp4RemuxerTest {

    private fun resource(name: String): File {
        val s = javaClass.classLoader!!.getResourceAsStream(name)!!
        val t = File.createTempFile("remux-src", ".mp4")
        s.use { i -> t.outputStream().use { o -> i.copyTo(o) } }
        return t
    }

    /** Minimal box walker so the assertions do not rely on our own parser. */
    private fun boxTypes(bytes: ByteArray): List<String> {
        val out = ArrayList<String>()
        var p = 0
        while (p + 8 <= bytes.size) {
            var size = ((bytes[p].toInt() and 0xFF) shl 24) or
                ((bytes[p + 1].toInt() and 0xFF) shl 16) or
                ((bytes[p + 2].toInt() and 0xFF) shl 8) or
                (bytes[p + 3].toInt() and 0xFF)
            val type = String(bytes, p + 4, 4, Charsets.ISO_8859_1)
            var hdr = 8
            if (size == 1) {
                size = 0; hdr = 16
            } else if (size == 0) {
                size = bytes.size - p
            }
            if (size < hdr) break
            out += type
            p += size
        }
        return out
    }

    @Test
    fun remuxDropsCttsAndKeepsSamplesIntact() {
        val src = resource("sample_gif_clip.mp4")
        val original = Mp4SampleReader.read(src)
        assertNotNull("source must parse with our reader", original)

        val target = File.createTempFile("remux-out", ".mp4")
        val result = Mp4Remuxer.remux(src, target)
        assertNotNull("remux must succeed on the X clip", result)
        assertTrue("must report that ctts was dropped", result!!.droppedCtts)
        assertTrue("output must be non-trivial", result.bytes > 1000)

        val outBytes = target.readBytes()
        // The rebuilt container must not carry the box that breaks strict parsers.
        val top = boxTypes(outBytes)
        assertTrue("must start with ftyp", top.first() == "ftyp")
        assertTrue("must contain moov", top.contains("moov"))
        assertTrue("must contain mdat", top.contains("mdat"))
        assertFalse("rebuilt container must not contain ctts",
            String(outBytes, Charsets.ISO_8859_1).contains("ctts"))

        // Our own reader must still understand the result.
        val normalised = Mp4SampleReader.read(target)
        assertNotNull("rebuilt file must parse", normalised)
        assertEquals("width preserved", original!!.width, normalised!!.width)
        assertEquals("height preserved", original.height, normalised.height)
        assertEquals("sample count preserved", original.samples.size, normalised.samples.size)
        assertEquals("SPS preserved", original.sps.size, normalised.sps.size)
        assertEquals("PPS preserved", original.pps.size, normalised.pps.size)

        // The H.264 bytes themselves must be untouched: compare every sample.
        val a = java.io.RandomAccessFile(src, "r")
        val b = java.io.RandomAccessFile(target, "r")
        try {
            for (i in original.samples.indices) {
                val sa = original.samples[i]
                val sb = normalised.samples[i]
                assertEquals("sample $i size", sa.size, sb.size)
                val ba = ByteArray(sa.size).also { a.seek(sa.offset); a.readFully(it) }
                val bb = ByteArray(sb.size).also { b.seek(sb.offset); b.readFully(it) }
                assertTrue("sample $i bytes must be identical", ba.contentEquals(bb))
            }
        } finally {
            a.close(); b.close()
        }

        println("remux: ${src.length()} -> ${result.bytes} bytes, " +
            "${original.samples.size} samples preserved")
        target.delete()
    }

    @Test
    fun remuxPreservesDuration() {
        val src = resource("sample_gif_clip.mp4")
        val original = Mp4SampleReader.read(src)!!
        val target = File.createTempFile("remux-dur", ".mp4")
        val result = Mp4Remuxer.remux(src, target)!!
        val normalised = Mp4SampleReader.read(target)!!

        val drift = kotlin.math.abs(original.durationMs - normalised.durationMs)
        println("duration: original=${original.durationMs}ms normalised=${normalised.durationMs}ms")
        assertTrue("duration must be preserved within 100ms, drifted ${drift}ms", drift <= 100)
        target.delete()
    }

    @Test
    fun remuxLeavesNonVideoInputAlone() {
        val junk = File.createTempFile("junk", ".mp4")
        try {
            junk.writeBytes(ByteArray(2048) { 0x11 })
            val target = File.createTempFile("junk-out", ".mp4")
            assertNull("remux must decline unparseable input", Mp4Remuxer.remux(junk, target))
            target.delete()
        } finally {
            junk.delete()
        }
    }
}
