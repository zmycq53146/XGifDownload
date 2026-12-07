package com.xgif.downloader

import com.xgif.downloader.gif.ColorQuantizer
import com.xgif.downloader.gif.GifEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Structural validation of the GIFs we emit.
 *
 * A GIF that "looks fine" is not proof: bad LZW or a wrong colour-table size
 * produces files that open in some viewers and not others. So this walks the
 * byte stream back and asserts the container is well formed — header, logical
 * screen descriptor, global colour table, per-frame graphic control extensions,
 * image descriptors, sub-block chains, and the trailer.
 */
class GifStructureTest {

    private data class Parsed(
        val width: Int,
        val height: Int,
        val globalTableSize: Int,
        val loopCount: Int?,
        val frames: List<Frame>,
        val endsWithTrailer: Boolean,
        val totalBytes: Int,
    )

    private data class Frame(
        val delayCentis: Int,
        val transparentIndex: Int,
        val hasTransparency: Boolean,
        val colorTableSize: Int,
        val dataBytes: Int,
    )

    /** Minimal but strict GIF89a walker, independent of the encoder. */
    private fun parse(bytes: ByteArray): Parsed {
        var p = 0
        fun u8(): Int = bytes[p++].toInt() and 0xFF
        fun u16(): Int = u8() or (u8() shl 8)
        fun subBlocks(): Int {
            var total = 0
            while (true) {
                val n = u8()
                if (n == 0) break
                p += n
                total += n
            }
            return total
        }

        val sig = String(bytes, 0, 6, Charsets.US_ASCII)
        assertEquals("GIF89a", sig)
        p = 6

        val width = u16()
        val height = u16()
        val packed = u8()
        u8() // background index
        u8() // aspect ratio

        val gctPresent = packed and 0x80 != 0
        val gctSize = if (gctPresent) 1 shl ((packed and 0x07) + 1) else 0
        if (gctPresent) p += 3 * gctSize

        var loopCount: Int? = null
        val frames = mutableListOf<Frame>()
        var pendingDelay = 0
        var pendingTransparent = 0
        var pendingHasTransparency = false
        var sawTrailer = false

        while (p < bytes.size) {
            when (val block = u8()) {
                0x21 -> { // extension
                    val label = u8()
                    when (label) {
                        0xF9 -> { // graphic control
                            val blockSize = u8()
                            val flags = u8()
                            pendingDelay = u16()
                            pendingTransparent = u8()
                            pendingHasTransparency = flags and 0x01 != 0
                            p += 1 // block terminator
                            if (blockSize != 4) error("bad GCE size")
                        }
                        0xFF -> { // application (NETSCAPE loop)
                            val blockSize = u8()
                            val app = String(bytes, p, blockSize, Charsets.US_ASCII)
                            p += blockSize
                            if (app == "NETSCAPE2.0") {
                                // Sub-blocks follow, then a 0x00 terminator.
                                var n = u8()
                                while (n != 0) {
                                    if (n >= 3) {
                                        val subId = u8()
                                        if (subId == 1) {
                                            loopCount = u8() or (u8() shl 8)
                                            p += n - 3
                                        } else {
                                            p += n - 1
                                        }
                                    } else {
                                        p += n
                                    }
                                    n = u8()
                                }
                            } else {
                                subBlocks()
                            }
                        }
                        else -> {
                            p += 1
                            subBlocks()
                        }
                    }
                }
                0x2C -> { // image descriptor
                    u16(); u16(); u16(); u16()
                    val imgPacked = u8()
                    val localTable = if (imgPacked and 0x80 != 0) {
                        1 shl ((imgPacked and 0x07) + 1)
                    } else 0
                    if (localTable > 0) p += 3 * localTable
                    u8() // LZW minimum code size
                    val dataLen = subBlocks()
                    frames += Frame(
                        delayCentis = pendingDelay,
                        transparentIndex = pendingTransparent,
                        hasTransparency = pendingHasTransparency,
                        colorTableSize = localTable,
                        dataBytes = dataLen,
                    )
                }
                0x3B -> {
                    sawTrailer = true
                    break
                }
                else -> error("unexpected block 0x${block.toString(16)} at $p")
            }
        }

        return Parsed(width, height, gctSize, loopCount, frames, sawTrailer, bytes.size)
    }

    private fun encodeGradient(frames: Int, w: Int = 48, h: Int = 48, colors: Int = 64): ByteArray {
        // Every frame is a distinct gradient so delta encoding stays meaningful.
        val out = ByteArrayOutputStream()
        val quantizer = ColorQuantizer(colors - 1)
        val sample = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            ColorQuantizer.pack(x * 255 / w, y * 255 / h, (x * 3 + y * 2) % 256)
        }
        quantizer.build(sample)
        quantizer.prepareLookup()
        val palette = quantizer.palette().copyOf(256.coerceAtMost(1 shl 8))

        GifEncoder(out, w, h, palette, loop = true).use { enc ->
            enc.start()
            for (f in 0 until frames) {
                val indices = ByteArray(w * h) { i ->
                    val x = i % w
                    val y = i / w
                    val r = ((x + f * 4) * 255 / w).coerceIn(0, 255)
                    val g = (y * 255 / h).coerceIn(0, 255)
                    val b = ((x + y + f * 8) % 256)
                    quantizer.indexOf(r, g, b).toByte()
                }
                enc.addFrame(
                    indices,
                    GifEncoder.FrameOptions(
                        delayCentis = 8,
                        optimizeDelta = f > 0,
                        transparentIndex = 255,
                    ),
                )
            }
            enc.finish()
        }
        return out.toByteArray()
    }

    @Test
    fun singleFrameGifIsWellFormed() {
        val bytes = encodeGradient(frames = 1)
        val gif = parse(bytes)
        assertEquals(48, gif.width)
        assertEquals(48, gif.height)
        assertTrue("needs a global colour table", gif.globalTableSize > 0)
        assertEquals(1, gif.frames.size)
        assertTrue("must end with trailer", gif.endsWithTrailer)
        assertTrue("frame must carry LZW data", gif.frames[0].dataBytes > 0)
    }

    @Test
    fun multiFrameGifHasCorrectFrameCountAndDelays() {
        val bytes = encodeGradient(frames = 12)
        val gif = parse(bytes)
        assertEquals("all frames must be present", 12, gif.frames.size)
        gif.frames.forEach {
            assertEquals("delay must survive the round trip", 8, it.delayCentis)
            assertTrue("frame must have data", it.dataBytes > 0)
        }
    }

    @Test
    fun infiniteLoopExtensionIsPresent() {
        val gif = parse(encodeGradient(frames = 3))
        assertEquals("loop count 0 means infinite", 0, gif.loopCount)
    }

    @Test
    fun noLoopWhenLoopDisabled() {
        val out = ByteArrayOutputStream()
        GifEncoder(out, 8, 8, IntArray(256) { it shl 16 }, loop = false).use { enc ->
            enc.start()
            enc.addFrame(ByteArray(64), GifEncoder.FrameOptions(10, false, null))
            enc.finish()
        }
        assertEquals(null, parse(out.toByteArray()).loopCount)
    }

    @Test
    fun deltaFramesActuallyShrinkStaticContent() {
        // A still image repeated: every frame after the first should be tiny.
        val w = 64
        val h = 64
        val palette = IntArray(256) { ColorQuantizer.pack(it, it, it) }
        val staticFrame = ByteArray(w * h) { ((it % w) / 8).toByte() }

        val out = ByteArrayOutputStream()
        GifEncoder(out, w, h, palette).use { enc ->
            enc.start()
            repeat(10) {
                enc.addFrame(staticFrame, GifEncoder.FrameOptions(10, true, 255))
            }
            enc.finish()
        }
        val gif = parse(out.toByteArray())
        assertEquals(10, gif.frames.size)
        val first = gif.frames.first().dataBytes
        val rest = gif.frames.drop(1)
        assertTrue(
            "identical frames should compress to almost nothing, first=$first rest=${rest.map { it.dataBytes }}",
            rest.all { it.dataBytes <= first / 4 },
        )
    }

    @Test
    fun transparencyOnlyDeclaredWhenRequired() {
        // With no delta optimisation and no transparent index, the frame must not
        // claim transparency — a wrong flag makes some viewers render garbage.
        val withoutTransparency = ByteArrayOutputStream()
        GifEncoder(withoutTransparency, 8, 8, IntArray(256) { it shl 8 }).use { enc ->
            enc.start()
            enc.addFrame(ByteArray(64), GifEncoder.FrameOptions(10, false, null))
            enc.finish()
        }
        val plain = parse(withoutTransparency.toByteArray()).frames.single()
        assertFalse("must not declare transparency", plain.hasTransparency)

        // A delta frame does need it.
        val withDelta = ByteArrayOutputStream()
        GifEncoder(withDelta, 8, 8, IntArray(256) { it shl 8 }).use { enc ->
            enc.start()
            enc.addFrame(ByteArray(64), GifEncoder.FrameOptions(10, false, null))
            enc.addFrame(ByteArray(64), GifEncoder.FrameOptions(10, true, 200))
            enc.finish()
        }
        val delta = parse(withDelta.toByteArray()).frames[1]
        assertTrue("delta frame must declare transparency", delta.hasTransparency)
        assertEquals(200, delta.transparentIndex)
    }

    @Test
    fun paletteSizeDrivesColorTableSize() {
        for (paletteSize in listOf(2, 4, 8, 16, 32, 64, 128, 256)) {
            val out = ByteArrayOutputStream()
            val palette = IntArray(paletteSize) { (it * 0x010101) and 0xFFFFFF }
            GifEncoder(out, 4, 4, palette).use { enc ->
                enc.start()
                enc.addFrame(ByteArray(16), GifEncoder.FrameOptions(10, false, null))
                enc.finish()
            }
            val gif = parse(out.toByteArray())
            assertEquals(
                "palette of $paletteSize must yield a table of $paletteSize",
                paletteSize,
                gif.globalTableSize,
            )
        }
    }

    @Test
    fun largeFrameCountStaysValid() {
        val gif = parse(encodeGradient(frames = 40, w = 32, h = 32))
        assertEquals(40, gif.frames.size)
        assertTrue(gif.endsWithTrailer)
    }

    @Test
    fun fileOnDiskIsParsableAfterWrite() {
        val bytes = encodeGradient(frames = 5)
        val file = File.createTempFile("structure", ".gif")
        try {
            file.writeBytes(bytes)
            val gif = parse(file.readBytes())
            assertEquals(5, gif.frames.size)
            assertEquals(bytes.size, gif.totalBytes)
        } finally {
            file.delete()
        }
    }
}
