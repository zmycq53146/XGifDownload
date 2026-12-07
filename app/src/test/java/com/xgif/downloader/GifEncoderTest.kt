package com.xgif.downloader

import com.xgif.downloader.gif.ColorQuantizer
import com.xgif.downloader.gif.GifEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class GifEncoderTest {

    private fun gradient(w: Int, h: Int, shift: Int): ByteArray {
        val quantizer = ColorQuantizer(64)
        val argb = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            ColorQuantizer.pack((x * 255 / w), (y * 255 / h), (x + y + shift) % 256)
        }
        quantizer.build(argb)
        quantizer.prepareLookup()
        val pal = quantizer.palette()
        return ByteArray(w * h) { i ->
            val c = argb[i]
            val idx = pal.indexOfFirst { it == c }.let { if (it >= 0) it else quantizer.indexOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF) }
            idx.coerceIn(0, 255).toByte()
        }
    }

    @Test
    fun writesValidGifHeaderAndTrailer() {
        val out = ByteArrayOutputStream()
        val palette = intArrayOf(0x000000, 0xFF0000, 0x00FF00, 0x0000FF)
        val w = 8
        val h = 8
        GifEncoder(out, w, h, palette).use { enc ->
            enc.start()
            val frame = ByteArray(w * h) { (it % 4).toByte() }
            enc.addFrame(frame, GifEncoder.FrameOptions(10, optimizeDelta = false, transparentIndex = null))
            enc.finish()
        }
        val bytes = out.toByteArray()
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertEquals(w, bytes[6].toInt() and 0xFF or ((bytes[7].toInt() and 0xFF) shl 8))
        assertEquals(h, bytes[8].toInt() and 0xFF or ((bytes[9].toInt() and 0xFF) shl 8))
        assertEquals(0x3B.toByte(), bytes.last())
        assertTrue(bytes.size > 20)
    }

    @Test
    fun headerDeclaresGlobalColorTableAndLoopExtension() {
        val out = ByteArrayOutputStream()
        GifEncoder(out, 4, 4, intArrayOf(0, 1, 2, 3, 4, 5, 6, 7)).use { enc ->
            enc.start()
            enc.addFrame(ByteArray(16), GifEncoder.FrameOptions(10, false, null))
            enc.finish()
        }
        val bytes = out.toByteArray()
        val packed = bytes[10].toInt() and 0xFF
        assertTrue("global color table flag must be set", packed and 0x80 != 0)
        val gctBits = (packed and 0x07) + 1
        assertEquals(3, gctBits) // 8 entries -> 3 bits
        val ascii = String(bytes, Charsets.ISO_8859_1)
        assertTrue("must contain NETSCAPE2.0 loop block", ascii.contains("NETSCAPE2.0"))
    }

    @Test
    fun deltaFramesAreSmallerThanFullFrames() {
        val w = 32
        val h = 32
        val palette = IntArray(256) { ColorQuantizer.pack(it, it, it) }
        val base = ByteArray(w * h) { ((it % w) % 8).toByte() }

        val fullOut = ByteArrayOutputStream()
        GifEncoder(fullOut, w, h, palette).use { enc ->
            enc.start()
            repeat(3) {
                enc.addFrame(base, GifEncoder.FrameOptions(10, optimizeDelta = false, transparentIndex = 255))
            }
            enc.finish()
        }

        val deltaOut = ByteArrayOutputStream()
        GifEncoder(deltaOut, w, h, palette).use { enc ->
            enc.start()
            repeat(3) {
                enc.addFrame(base, GifEncoder.FrameOptions(10, optimizeDelta = true, transparentIndex = 255))
            }
            enc.finish()
        }

        assertTrue(
            "delta frames (${deltaOut.size()}) should be much smaller than full (${fullOut.size()})",
            deltaOut.size() < fullOut.size(),
        )
    }

    @Test
    fun quantizerRespectsColorBudget() {
        val q = ColorQuantizer(16)
        val pixels = IntArray(4096) { i ->
            ColorQuantizer.pack(i % 256, (i / 16) % 256, (i / 256) % 256)
        }
        q.build(pixels)
        assertTrue("palette must be capped", q.size <= 16)
        assertTrue("palette must not be empty", q.size > 0)
        q.prepareLookup()
        val pal = q.palette()
        for (i in 0 until 500) {
            val idx = q.indexOf(i % 256, (i * 7) % 256, (i * 13) % 256)
            assertTrue("index in range", idx in pal.indices)
        }
    }

    @Test
    fun paletteIsStableForFewColors() {
        val q = ColorQuantizer(256)
        val colors = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0xFFFFFF, 0x000000)
        q.build(IntArray(50) { colors[it % colors.size] })
        assertEquals(5, q.size)
        val pal = q.palette().toSet()
        colors.forEach { assertTrue("palette must keep 0x${it.toString(16)}", it in pal) }
    }

    @Test
    fun outputIsWritableToDiskAndReachesTrailer() {
        val out = ByteArrayOutputStream()
        val palette = IntArray(256) { ColorQuantizer.pack(it, 255 - it, (it * 3) % 256) }
        GifEncoder(out, 16, 16, palette).use { enc ->
            enc.start()
            for (f in 0 until 4) {
                val px = gradient(16, 16, f * 20)
                enc.addFrame(px, GifEncoder.FrameOptions(12, true, 255))
            }
            enc.finish()
        }
        val file = File.createTempFile("test", ".gif")
        try {
            file.writeBytes(out.toByteArray())
            assertTrue("gif should have content", file.length() > 100)
            val bytes = Files.readAllBytes(file.toPath())
            assertEquals(0x3B.toByte(), bytes.last())
        } finally {
            file.delete()
        }
    }

    @Test
    fun emptyPaletteIsRejected() {
        val out = ByteArrayOutputStream()
        val result = runCatching { GifEncoder(out, 4, 4, IntArray(0)) }
        assertTrue(result.isFailure)
    }
}
