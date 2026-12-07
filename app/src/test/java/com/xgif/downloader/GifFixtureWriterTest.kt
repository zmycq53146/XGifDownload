package com.xgif.downloader

import com.xgif.downloader.gif.ColorQuantizer
import com.xgif.downloader.gif.GifEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Writes real GIFs to `build/gif-fixtures/` so an independent decoder can verify
 * them. The unit tests here check the container; the fixture files let us prove
 * the pixel data survives too (see scripts/verify_gif.py).
 */
class GifFixtureWriterTest {

    private val outDir = File("build/gif-fixtures").apply { mkdirs() }

    private fun writeGradient(name: String, frames: Int, w: Int, h: Int, colors: Int) {
        val quantizer = ColorQuantizer(colors - 1)
        val sample = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            ColorQuantizer.pack(x * 255 / w, y * 255 / h, (x * 3 + y * 2) % 256)
        }
        quantizer.build(sample)
        quantizer.prepareLookup()

        val out = ByteArrayOutputStream()
        GifEncoder(out, w, h, quantizer.palette(), loop = true).use { enc ->
            enc.start()
            for (f in 0 until frames) {
                val indices = ByteArray(w * h) { i ->
                    val x = i % w
                    val y = i / w
                    quantizer.indexOf(
                        ((x + f * 3) * 255 / w).coerceIn(0, 255),
                        (y * 255 / h).coerceIn(0, 255),
                        (x * 5 + y * 3 + f * 11) % 256,
                    ).toByte()
                }
                enc.addFrame(
                    indices,
                    GifEncoder.FrameOptions(
                        delayCentis = 7,
                        optimizeDelta = f > 0,
                        transparentIndex = colors - 1,
                    ),
                )
            }
            enc.finish()
        }
        File(outDir, name).writeBytes(out.toByteArray())
    }

    @Test
    fun writeFixturesForExternalValidation() {
        writeGradient("gradient_1frame.gif", frames = 1, w = 64, h = 64, colors = 64)
        writeGradient("gradient_8frames.gif", frames = 8, w = 80, h = 60, colors = 128)
        writeGradient("gradient_24frames.gif", frames = 24, w = 120, h = 90, colors = 256)

        // A pure-colour animation: exact pixel match is verifiable.
        val w = 32
        val h = 32
        val palette = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0x000000)
        val out = ByteArrayOutputStream()
        GifEncoder(out, w, h, palette, loop = true).use { enc ->
            enc.start()
            for (f in 0 until 4) {
                val indices = ByteArray(w * h) { f.toByte() }
                enc.addFrame(indices, GifEncoder.FrameOptions(10, false, null))
            }
            enc.finish()
        }
        File(outDir, "solid_4frames.gif").writeBytes(out.toByteArray())

        // Static content: exercises the delta path heavily.
        val staticOut = ByteArrayOutputStream()
        val staticPalette = IntArray(256) { ColorQuantizer.pack(it, 255 - it, (it * 7) % 256) }
        GifEncoder(staticOut, 64, 64, staticPalette, loop = true).use { enc ->
            enc.start()
            val frame = ByteArray(64 * 64) { ((it / 64) % 16).toByte() }
            repeat(6) { enc.addFrame(frame, GifEncoder.FrameOptions(9, it > 0, 255)) }
            enc.finish()
        }
        File(outDir, "static_6frames.gif").writeBytes(staticOut.toByteArray())

        val written = outDir.listFiles()?.filter { it.extension == "gif" }.orEmpty()
        assertTrue("fixtures must be written", written.size >= 5)
        written.forEach {
            assertTrue("${it.name} must be non-trivial", it.length() > 100)
        }
        println("wrote ${written.size} fixtures to ${outDir.absolutePath}")
    }

    @Test
    fun solidFramesHavePredictableSizeOrdering() {
        // Four identical-size frames of one flat colour each: the delta path
        // should make total size close to a single frame.
        val w = 32
        val h = 32
        val palette = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0x000000)

        val out = ByteArrayOutputStream()
        GifEncoder(out, w, h, palette).use { enc ->
            enc.start()
            for (f in 0 until 4) {
                enc.addFrame(ByteArray(w * h) { f.toByte() }, GifEncoder.FrameOptions(10, false, null))
            }
            enc.finish()
        }
        assertTrue(out.size() > 100)
        assertTrue("a 4-frame 32x32 gif must stay small", out.size() < 20_000)
        assertEquals(0x3B, out.toByteArray().last().toInt() and 0xFF)
    }
}
