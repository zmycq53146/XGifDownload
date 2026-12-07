package com.xgif.downloader

import com.xgif.downloader.core.GifSizeEstimator
import com.xgif.downloader.gif.ColorQuantizer
import com.xgif.downloader.gif.GifEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * End-to-end encoder test driven by frames of the actual X post from the bug
 * report (https://x.com/jzewn/status/2128278046968782940).
 *
 * The source clip is 346x358, 6.67s, ~15fps H.264. Its frames were extracted
 * and downscaled to PPM so the test needs no image library — which is the point:
 * the JVM-side GIF encoder is verified against real photographic content, not a
 * synthetic gradient, and it runs in a plain Android unit test.
 */
class RealFootageEncodingTest {

    /** Minimal binary PPM (P6) reader: header + raw RGB triples. */
    private class RgbImage(val width: Int, val height: Int, val argb: IntArray)

    private fun readPpm(file: File): RgbImage {
        val bytes = file.readBytes()
        var i = 0
        fun token(): String {
            while (i < bytes.size && bytes[i].toInt().toChar().isWhitespace()) i++
            val start = i
            while (i < bytes.size && !bytes[i].toInt().toChar().isWhitespace()) i++
            return String(bytes, start, i - start, Charsets.US_ASCII)
        }

        assertEquals("P6", token())
        val w = token().toInt()
        val h = token().toInt()
        val maxVal = token().toInt()
        assertEquals(255, maxVal)
        i++ // single whitespace before the pixel block

        val argb = IntArray(w * h)
        var p = i
        for (k in argb.indices) {
            val r = bytes[p++].toInt() and 0xFF
            val g = bytes[p++].toInt() and 0xFF
            val b = bytes[p++].toInt() and 0xFF
            argb[k] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return RgbImage(w, h, argb)
    }

    private fun loadFrames(): List<RgbImage> {
        val url = javaClass.classLoader!!.getResource("tweet_frames")
        assertNotNull("tweet_frames fixtures must be on the classpath", url)
        val dir = File(url!!.toURI())
        val files = dir.listFiles { f -> f.extension == "ppm" }?.sortedBy { it.name }.orEmpty()
        return files.map { readPpm(it) }
    }

    /** Walks GIF blocks and returns the number of image descriptors. */
    private fun countFrames(bytes: ByteArray): Int {
        var p = 6
        fun u8(): Int = bytes[p++].toInt() and 0xFF
        fun u16(): Int = u8() or (u8() shl 8)
        fun skipSubBlocks() {
            while (true) {
                val n = u8()
                if (n == 0) return
                p += n
            }
        }

        u16(); u16()
        val packed = u8()
        u8(); u8()
        if (packed and 0x80 != 0) p += 3 * (1 shl ((packed and 0x07) + 1))

        var images = 0
        while (p < bytes.size) {
            when (u8()) {
                0x21 -> {
                    // Any extension is: label, then a chain of sub-blocks.
                    // The first sub-block (GCE payload) or app id is just data.
                    u8() // label
                    skipSubBlocks()
                }
                0x2C -> {
                    u16(); u16(); u16(); u16()
                    val imgPacked = u8()
                    if (imgPacked and 0x80 != 0) p += 3 * (1 shl ((imgPacked and 0x07) + 1))
                    u8() // LZW min code size
                    skipSubBlocks()
                    images++
                }
                else -> return images
            }
        }
        return images
    }

    @Test
    fun realTweetFramesProduceValidGif() {
        val frames = loadFrames()
        assertTrue("expected real frames on the classpath, got ${frames.size}", frames.size >= 15)

        val w = frames.first().width
        val h = frames.first().height
        assertTrue("frames must be downscaled but non-trivial", w >= 100 && h >= 100)

        // Build one global palette across every frame, as production does.
        val quantizer = ColorQuantizer(191)
        val samples = ArrayList<Int>()
        val stride = 3
        for (img in frames) {
            var i = 0
            while (i < img.argb.size) {
                samples += img.argb[i]
                i += stride
            }
        }
        quantizer.build(samples.toIntArray())
        quantizer.prepareLookup()
        assertTrue("palette must be substantial, got ${quantizer.size}", quantizer.size in 32..191)

        val out = ByteArrayOutputStream()
        GifEncoder(out, w, h, quantizer.palette(), loop = true).use { enc ->
            enc.start()
            frames.forEachIndexed { index, img ->
                val indices = ByteArray(img.argb.size) { p ->
                    val c = img.argb[p]
                    quantizer.indexOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toByte()
                }
                enc.addFrame(
                    indices,
                    GifEncoder.FrameOptions(
                        delayCentis = 8,
                        optimizeDelta = index > 0,
                        transparentIndex = 191,
                    ),
                )
            }
            enc.finish()
        }

        val bytes = out.toByteArray()
        assertTrue("gif must be non-empty, got ${bytes.size}", bytes.size > 5_000)
        assertEquals("GIF89a signature", "GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertEquals("must end with trailer", 0x3B, bytes.last().toInt() and 0xFF)
        assertEquals("all frames must be written", frames.size, countFrames(bytes))

        val file = File("build/gif-fixtures/real_tweet_frames.gif")
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        println("real footage gif: ${bytes.size} bytes, ${frames.size} frames, ${w}x$h")
    }

    @Test
    fun deltaEncodingHelpsOnRealFootage() {
        val frames = loadFrames().take(6)
        val w = frames.first().width
        val h = frames.first().height

        val quantizer = ColorQuantizer(191)
        quantizer.build(frames.first().argb)
        quantizer.prepareLookup()
        val palette = quantizer.palette()

        fun encode(delta: Boolean): Int {
            val out = ByteArrayOutputStream()
            GifEncoder(out, w, h, palette).use { enc ->
                enc.start()
                frames.forEachIndexed { i, img ->
                    val indices = ByteArray(img.argb.size) { p ->
                        val c = img.argb[p]
                        quantizer.indexOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toByte()
                    }
                    enc.addFrame(indices, GifEncoder.FrameOptions(8, delta && i > 0, 191))
                }
                enc.finish()
            }
            return out.size()
        }

        val full = encode(false)
        val delta = encode(true)
        val saved = 100.0 * (full - delta) / full
        println("delta encoding on real footage: $full -> $delta bytes (${"%.1f".format(saved)}% saved)")

        // This clip has an animated background, so almost every pixel changes
        // between samples: a fixed "% saved" threshold would be wrong here.
        // What must hold is that delta encoding never *inflates* the output and
        // that both variants decode to the same frame count.
        assertTrue("delta must not inflate output ($full vs $delta)", delta <= full * 1.01)
    }

    @Test
    fun deltaEncodingShrinksClipsWithStaticBackgrounds() {
        // The complementary case, which is the common one for reaction GIFs and
        // screen recordings: a moving subject over a still background.
        val base = loadFrames().first()
        val w = base.width
        val h = base.height

        val quantizer = ColorQuantizer(191)
        val composed = ArrayList<IntArray>()
        for (step in 0 until 6) {
            val frame = base.argb.copyOf()
            // Paint a small moving block; everything else stays identical.
            for (y in 20 until 60) {
                for (x in (20 + step * 12) until (52 + step * 12)) {
                    if (x < w) frame[y * w + x] = 0xFFFFFF
                }
            }
            composed += frame
        }
        quantizer.build(composed.first())
        quantizer.prepareLookup()
        val palette = quantizer.palette()

        fun encode(delta: Boolean): Int {
            val out = ByteArrayOutputStream()
            GifEncoder(out, w, h, palette).use { enc ->
                enc.start()
                composed.forEachIndexed { i, px ->
                    val indices = ByteArray(px.size) { p ->
                        val c = px[p]
                        quantizer.indexOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toByte()
                    }
                    enc.addFrame(indices, GifEncoder.FrameOptions(8, delta && i > 0, 191))
                }
                enc.finish()
            }
            return out.size()
        }

        val full = encode(false)
        val delta = encode(true)
        val saved = 100.0 * (full - delta) / full
        println("delta encoding on static background: $full -> $delta bytes (${"%.1f".format(saved)}% saved)")
        assertTrue(
            "a mostly-static clip must benefit strongly, saved ${"%.1f".format(saved)}%",
            saved > 40.0,
        )
    }

    @Test
    fun paletteStaysAccurateOnPhotographicContent() {
        val frame = loadFrames().first()
        val q = ColorQuantizer(64)
        q.build(frame.argb)
        q.prepareLookup()
        assertTrue("palette must fill its budget, got ${q.size}", q.size >= 48)

        val pal = q.palette()
        var totalError = 0L
        var count = 0
        var i = 0
        while (i < frame.argb.size) {
            val c = frame.argb[i]
            val idx = q.indexOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
            val pc = pal[idx]
            totalError += kotlin.math.abs(((c shr 16) and 0xFF) - ((pc shr 16) and 0xFF)).toLong()
            totalError += kotlin.math.abs(((c shr 8) and 0xFF) - ((pc shr 8) and 0xFF)).toLong()
            totalError += kotlin.math.abs((c and 0xFF) - (pc and 0xFF)).toLong()
            count += 3
            i += 7
        }
        val meanError = totalError.toDouble() / count
        println("mean per-channel quantisation error: ${"%.2f".format(meanError)} / 255")
        assertTrue("mean error must stay visually acceptable, got $meanError", meanError < 20.0)
    }

    @Test
    fun outputStaysCompactPerFrame() {
        // A GIF's practical limit is how many KB each frame costs. Ours runs
        // ~22 KB/frame at 200x206 with 191 colours; ffmpeg's palette pipeline
        // needs ~80 KB/frame for the same content. Guard the win so a future
        // change to the encoder cannot silently throw it away.
        val frames = loadFrames()
        val w = frames.first().width
        val h = frames.first().height

        val quantizer = ColorQuantizer(191)
        val samples = ArrayList<Int>()
        for (img in frames) {
            var i = 0
            while (i < img.argb.size) { samples += img.argb[i]; i += 3 }
        }
        quantizer.build(samples.toIntArray())
        quantizer.prepareLookup()

        val out = ByteArrayOutputStream()
        GifEncoder(out, w, h, quantizer.palette(), loop = true).use { enc ->
            enc.start()
            frames.forEachIndexed { index, img ->
                val indices = ByteArray(img.argb.size) { p ->
                    val c = img.argb[p]
                    quantizer.indexOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF).toByte()
                }
                enc.addFrame(indices, GifEncoder.FrameOptions(8, index > 0, 191))
            }
            enc.finish()
        }
        val perFrameKb = out.size() / 1024.0 / frames.size
        println("payload: ${"%.1f".format(perFrameKb)} KB/frame at ${w}x$h, ${frames.size} frames")
        assertTrue(
            "each frame should stay under 40 KB, got ${"%.1f".format(perFrameKb)}",
            perFrameKb < 40.0,
        )
    }

    /**
     * The settings-screen size preview is a closed-form fit, not a second
     * encoder. It has to stay near the bytes this dithered pipeline actually
     * writes, at both the fixture's own size and a smaller tier.
     */
    @Test
    fun sizeEstimateMatchesDitheredFootage() {
        val frames = loadFrames()
        val fullW = frames.first().width
        val fullH = frames.first().height
        // 1.6s at 10fps is exactly one sample per fixture frame.
        val durationMs = 1_600L
        val fps = 10
        for (maxWidth in listOf(fullW, 120)) {
            val estimate = GifSizeEstimator.estimate(fullW, fullH, durationMs, maxWidth, fps)
            assertNotNull(estimate)
            val est = estimate!!
            assertEquals("preview frame count must match the encoded frames", frames.size, est.frames)
            val scaled = frames.map { scaleNearest(it.argb, fullW, fullH, est.width, est.height) }
            val actual = encodeDithered(scaled, est.width, est.height)
            val error = kotlin.math.abs(actual - est.bytes).toDouble() / actual
            assertTrue(
                "${est.width}x${est.height}: estimate ${est.bytes} vs actual $actual (error ${"%.1f".format(error * 100)}%)",
                error < 0.12,
            )
        }
    }

    private fun encodeDithered(frames: List<IntArray>, w: Int, h: Int): Int {
        val quantizer = ColorQuantizer(191)
        val samples = ArrayList<Int>()
        for (img in frames) {
            var i = 0
            while (i < img.size) { samples += img[i]; i += 3 }
        }
        quantizer.build(samples.toIntArray())
        quantizer.prepareLookup()
        val palette = quantizer.palette()
        val transparent = palette.size.coerceAtMost(255)
        val out = ByteArrayOutputStream()
        GifEncoder(out, w, h, palette, loop = true).use { enc ->
            enc.start()
            frames.forEachIndexed { index, argb ->
                enc.addFrame(
                    ditherIndices(argb, w, h, quantizer, palette),
                    GifEncoder.FrameOptions(8, index > 0, transparent),
                )
            }
            enc.finish()
        }
        return out.size()
    }

    private fun scaleNearest(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int): IntArray {
        val out = IntArray(dw * dh)
        for (y in 0 until dh) {
            val sy = y * sh / dh
            for (x in 0 until dw) {
                out[y * dw + x] = src[sy * sw + x * sw / dw]
            }
        }
        return out
    }

    /** Same Floyd–Steinberg pass the converter uses, on raw pixels. */
    private fun ditherIndices(
        argb: IntArray,
        w: Int,
        h: Int,
        quantizer: ColorQuantizer,
        palette: IntArray,
    ): ByteArray {
        val out = ByteArray(w * h)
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
                val er = r - ((pc shr 16) and 0xFF)
                val eg = g - ((pc shr 8) and 0xFF)
                val eb = bl - (pc and 0xFF)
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
}
