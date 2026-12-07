package com.xgif.downloader.gif

/**
 * Median-cut colour quantiser.
 *
 * Build a palette once per animation from a sampled set of pixels, then map
 * every frame's pixels onto it. Pure Kotlin so it is unit-testable on the JVM.
 */
class ColorQuantizer(private val maxColors: Int = 256) {

    private val paletteColors = ArrayList<Int>(maxColors)
    private var lookup: IntArray? = null

    /** Cached snapshot so hot loops never pay for a fresh copy. */
    private var paletteSnapshot: IntArray? = null

    fun palette(): IntArray {
        paletteSnapshot?.let { if (it.size == paletteColors.size) return it }
        val copy = paletteColors.toIntArray()
        paletteSnapshot = copy
        return copy
    }

    val size: Int get() = paletteColors.size

    /**
     * Builds the palette from [argb] pixels, examining every [step]-th pixel.
     * Colours are treated as opaque RGB.
     */
    fun build(argb: IntArray, step: Int = 1) {
        paletteColors.clear()
        paletteSnapshot = null
        lookup = null
        if (argb.isEmpty()) return

        val histogram = HashMap<Int, Int>(1 shl 13)
        val stride = step.coerceAtLeast(1)
        var i = 0
        while (i < argb.size) {
            val c = argb[i] and 0x00FFFFFF
            histogram[c] = (histogram[c] ?: 0) + 1
            i += stride
        }
        if (histogram.isEmpty()) return

        if (histogram.size <= maxColors) {
            paletteColors.addAll(histogram.keys.sorted())
            return
        }

        val keys = IntArray(histogram.size)
        val weights = IntArray(histogram.size)
        var idx = 0
        for ((c, n) in histogram) {
            keys[idx] = c
            weights[idx] = n
            idx++
        }

        val buckets = ArrayList<Bucket>(maxColors * 2)
        buckets += Bucket(0, keys.size - 1)
        buckets.forEach { bindChannels(it, keys) }

        while (buckets.size < maxColors) {
            val target = buckets
                .filter { it.count > 1 && !it.locked }
                .maxByOrNull { it.score }
                ?: break

            val mid = split(target, keys, weights)
            if (mid == null) {
                target.locked = true
                continue
            }
            val left = Bucket(target.lo, mid)
            val right = Bucket(mid + 1, target.hi)
            bindChannels(left, keys)
            bindChannels(right, keys)
            buckets.remove(target)
            buckets += left
            buckets += right
        }

        for (b in buckets) {
            var r = 0.0
            var g = 0.0
            var bl = 0.0
            var w = 0.0
            for (i2 in b.lo..b.hi) {
                val c = keys[i2]
                val n = weights[i2].toDouble()
                r += ((c shr 16) and 0xFF) * n
                g += ((c shr 8) and 0xFF) * n
                bl += (c and 0xFF) * n
                w += n
            }
            if (w <= 0.0) continue
            paletteColors += pack(
                (r / w).toInt().coerceIn(0, 255),
                (g / w).toInt().coerceIn(0, 255),
                (bl / w).toInt().coerceIn(0, 255),
            )
        }
        paletteColors.sort()
    }

    /** Chooses the widest channel, sorts the slice on it, splits at the median. */
    private fun split(b: Bucket, keys: IntArray, weights: IntArray): Int? {
        if (b.hi - b.lo < 1) return null
        val shift = b.widestShift
        val count = b.hi - b.lo + 1
        val order = IntArray(count) { it }
        val base = b.lo
        val sorted = order.sortedBy { (keys[base + it] shr shift) and 0xFF }

        val newKeys = IntArray(count)
        val newWeights = IntArray(count)
        for (i in 0 until count) {
            newKeys[i] = keys[base + sorted[i]]
            newWeights[i] = weights[base + sorted[i]]
        }
        newKeys.copyInto(keys, base)
        newWeights.copyInto(weights, base)

        var total = 0L
        for (i in b.lo..b.hi) total += weights[i]
        if (total <= 0L) return null

        var acc = 0L
        var mid = b.lo
        for (i in b.lo..b.hi) {
            acc += weights[i]
            if (acc * 2 >= total) {
                mid = i
                break
            }
        }
        if (mid >= b.hi) mid = b.hi - 1
        if (mid < b.lo) mid = b.lo
        if (mid == b.hi) return null
        return mid
    }

    private fun bindChannels(b: Bucket, keys: IntArray) {
        var minR = 255; var maxR = 0
        var minG = 255; var maxG = 0
        var minB = 255; var maxB = 0
        for (i in b.lo..b.hi) {
            val c = keys[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val bl = c and 0xFF
            if (r < minR) minR = r; if (r > maxR) maxR = r
            if (g < minG) minG = g; if (g > maxG) maxG = g
            if (bl < minB) minB = bl; if (bl > maxB) maxB = bl
        }
        val rSpan = maxR - minR
        val gSpan = maxG - minG
        val bSpan = maxB - minB
        b.widestShift = when {
            rSpan >= gSpan && rSpan >= bSpan -> 16
            gSpan >= bSpan -> 8
            else -> 0
        }
        b.count = b.hi - b.lo + 1
        b.score = Math.max(rSpan, Math.max(gSpan, bSpan)) * b.count.toLong()
    }

    // ---------------------------------------------------------------- mapping

    /** Precomputes a 32K-entry lookup so per-pixel mapping is O(1). */
    fun prepareLookup() {
        val pal = paletteColors.toIntArray()
        if (pal.isEmpty()) { lookup = null; return }
        val table = IntArray(1 shl 15)
        for (key in table.indices) {
            val r = ((key shr 10) and 0x1F) shl 3
            val g = ((key shr 5) and 0x1F) shl 3
            val b = (key and 0x1F) shl 3
            table[key] = nearestIndex(r, g, b, pal)
        }
        lookup = table
    }

    /** Palette index for an RGB triple, using the fast table when available. */
    fun indexOf(r: Int, g: Int, b: Int): Int {
        val key = ((r.coerceIn(0, 255) shr 3) shl 10) or
            ((g.coerceIn(0, 255) shr 3) shl 5) or
            (b.coerceIn(0, 255) shr 3)
        val table = lookup
        return if (table != null) table[key] else nearestIndex(r, g, b, palette())
    }

    private fun nearestIndex(r: Int, g: Int, b: Int, pal: IntArray): Int {
        var best = 0
        var bestDist = Int.MAX_VALUE
        for (i in pal.indices) {
            val c = pal[i]
            val dr = r - ((c shr 16) and 0xFF)
            val dg = g - ((c shr 8) and 0xFF)
            val db = b - (c and 0xFF)
            // Green is weighted highest: closest to perceived difference.
            val d = dr * dr * 3 + dg * dg * 6 + db * db
            if (d < bestDist) {
                bestDist = d
                best = i
            }
        }
        return best
    }

    private class Bucket(val lo: Int, val hi: Int) {
        var widestShift: Int = 16
        var count: Int = hi - lo + 1
        var score: Long = 0
        var locked: Boolean = false
    }

    companion object {
        fun pack(r: Int, g: Int, b: Int): Int =
            (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }
}
