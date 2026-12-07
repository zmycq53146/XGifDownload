package com.xgif.downloader.gif

import java.io.OutputStream

/**
 * Streaming GIF89a encoder.
 *
 * Writes a global palette, then one full frame per [addFrame] call. Each frame
 * is delta-transparent against the previous one when [FrameOptions.optimizeDelta]
 * is set, which typically halves the file size for animations with static
 * backgrounds (very common for the reaction GIFs people post on X).
 */
class GifEncoder(
    private val out: OutputStream,
    private val width: Int,
    private val height: Int,
    private val palette: IntArray,
    private val loop: Boolean = true,
) : AutoCloseable {

    data class FrameOptions(
        val delayCentis: Int,
        val optimizeDelta: Boolean = true,
        /** Pixels of the previous frame to leave untouched, or null for a full frame. */
        val transparentIndex: Int? = null,
    )

    private var started = false
    private var finished = false
    private var previousIndices: ByteArray? = null
    private val lzw = LzwEncoder()

    init {
        require(width > 0 && height > 0) { "invalid GIF size" }
        require(palette.isNotEmpty()) { "empty palette" }
    }

    fun start() {
        if (started) return
        started = true
        writeHeader()
    }

    /**
     * Adds one frame given palette indices, one byte per pixel, row-major.
     * [indices] must be [width] * [height] bytes.
     */
    fun addFrame(indices: ByteArray, options: FrameOptions) {
        require(indices.size == width * height) {
            "frame must be ${width * height} bytes, got ${indices.size}"
        }
        start()

        val prev = previousIndices
        val transparentIndex = options.transparentIndex
        val useDelta = options.optimizeDelta && prev != null && transparentIndex != null

        // Work out the smallest rectangle that actually changed. Encoding just
        // that region is the single biggest win for screen-capture and reaction
        // clips, where most of the frame is static between samples.
        var left = width
        var top = height
        var right = -1
        var bottom = -1

        val pixels: ByteArray
        var subWidth = width
        var subHeight = height
        var subLeft = 0
        var subTop = 0

        if (useDelta) {
            for (y in 0 until height) {
                val rowStart = y * width
                for (x in 0 until width) {
                    if (indices[rowStart + x] != prev!![rowStart + x]) {
                        if (x < left) left = x
                        if (x > right) right = x
                        if (y < top) top = y
                        if (y > bottom) bottom = y
                    }
                }
            }

            if (right < 0) {
                // Nothing changed: emit a 1x1 transparent pixel so timing holds.
                pixels = byteArrayOf(transparentIndex!!.toByte())
                subWidth = 1
                subHeight = 1
                subLeft = 0
                subTop = 0
            } else {
                subWidth = right - left + 1
                subHeight = bottom - top + 1
                subLeft = left
                subTop = top
                pixels = ByteArray(subWidth * subHeight)
                for (y in 0 until subHeight) {
                    val src = (top + y) * width + left
                    val dst = y * subWidth
                    System.arraycopy(indices, src, pixels, dst, subWidth)
                }
            }
        } else {
            pixels = indices
        }

        // Graphic Control Extension. Disposal 1 leaves the canvas in place so
        // the next delta frame can build on it.
        writeByte(0x21); writeByte(0xF9); writeByte(0x04)
        val flags = if (useDelta) 0x01 or 0x04 else 0x04
        writeByte(flags)
        writeShort(options.delayCentis.coerceIn(1, 65535))
        writeByte(if (useDelta) transparentIndex!! and 0xFF else 0)
        writeByte(0x00)

        // Image Descriptor, positioned at the changed region.
        writeByte(0x2C)
        writeShort(subLeft); writeShort(subTop)
        writeShort(subWidth); writeShort(subHeight)
        writeByte(0x00) // no local palette, not interlaced

        lzw.encode(pixels, out, minCodeSize)
        previousIndices = indices.copyOf()
    }

    fun finish() {
        if (finished || !started) return
        finished = true
        writeByte(0x3B) // trailer
        out.flush()
    }

    /** Closes the underlying stream after writing the trailer. */
    override fun close() {
        finish()
        runCatching { out.close() }
    }

    // ------------------------------------------------------------- internals

    private val minCodeSize: Int
        get() {
            var bits = 1
            while ((1 shl bits) < palette.size) bits++
            return bits.coerceIn(1, 8)
        }

    private fun writeHeader() {
        "GIF89a".forEach { writeByte(it.code) }
        writeShort(width); writeShort(height)

        val tableBits = paletteTableBits()
        val gctSizeField = tableBits - 1
        writeByte(0x80 or 0x70 or gctSizeField) // GCT present, 8-bit colour resolution
        writeByte(0x00) // background colour index
        writeByte(0x00) // pixel aspect ratio

        val entries = 1 shl tableBits
        for (i in 0 until entries) {
            val c = palette.getOrElse(i) { 0 }
            writeByte((c shr 16) and 0xFF)
            writeByte((c shr 8) and 0xFF)
            writeByte(c and 0xFF)
        }

        if (loop) {
            // NETSCAPE2.0 application extension: infinite loop.
            writeByte(0x21); writeByte(0xFF); writeByte(0x0B)
            "NETSCAPE2.0".forEach { writeByte(it.code) }
            writeByte(0x03); writeByte(0x01)
            writeShort(0) // 0 = loop forever
            writeByte(0x00)
        }
    }

    private fun paletteTableBits(): Int {
        var bits = 1
        while ((1 shl bits) < palette.size) bits++
        return bits.coerceIn(1, 8)
    }

    private fun writeByte(v: Int) {
        out.write(v and 0xFF)
    }

    private fun writeShort(v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }
}

/**
 * GIF-flavoured LZW. Emits image data in sub-blocks of at most 255 bytes, as
 * required by GIF89a.
 *
 * Code-width timing follows the reference decoder's behaviour exactly: after
 * adding a dictionary entry, the width grows as soon as the *next* code would
 * not fit — the encoder must increase before emitting that code, not after.
 */
private class LzwEncoder {

    fun encode(indices: ByteArray, out: OutputStream, minCodeSize: Int) {
        val clearCode = 1 shl minCodeSize
        val endCode = clearCode + 1

        val block = ByteArray(255)
        var blockLen = 0
        var bitBuffer = 0
        var bitCount = 0

        fun flushBlock() {
            if (blockLen > 0) {
                out.write(blockLen)
                out.write(block, 0, blockLen)
                blockLen = 0
            }
        }

        out.write(minCodeSize)

        var codeSize = minCodeSize + 1
        var nextCode = endCode + 1

        fun emit(code: Int) {
            bitBuffer = bitBuffer or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                block[blockLen++] = (bitBuffer and 0xFF).toByte()
                bitBuffer = bitBuffer ushr 8
                bitCount -= 8
                if (blockLen == 255) flushBlock()
            }
        }

        // Dictionary: prefix code (up to 12 bits) + next byte -> code.
        var dict = HashMap<Int, Int>(4096)
        val tableLimit = 4095

        emit(clearCode)

        if (indices.isNotEmpty()) {
            var prefix = indices[0].toInt() and 0xFF
            for (i in 1 until indices.size) {
                val k = indices[i].toInt() and 0xFF
                val key = (prefix shl 8) or k
                val existing = dict[key]
                if (existing != null) {
                    prefix = existing
                    continue
                }
                emit(prefix)
                if (nextCode <= tableLimit) {
                    dict[key] = nextCode++
                    // Grow only when the *next* emitted code needs the extra bit.
                    if (nextCode > (1 shl codeSize) && codeSize < 12) {
                        codeSize++
                    }
                } else {
                    emit(clearCode)
                    dict = HashMap(4096)
                    codeSize = minCodeSize + 1
                    nextCode = endCode + 1
                }
                prefix = k
            }
            emit(prefix)
        }

        emit(endCode)

        // Flush any residual bits, padding the final byte with zeros.
        if (bitCount > 0) {
            block[blockLen++] = (bitBuffer and 0xFF).toByte()
            if (blockLen == 255) flushBlock()
        }
        flushBlock()
        out.write(0) // block terminator
    }
}
