package app.homescii

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns pictures (one or many frames of ARGB pixels) into "dots in colour", the look of the
 * ascii.rest scenes: square cells, each one of " ·•●" sized by how bright it is, drawn in the
 * cell's own colour from a palette of at most 64.
 */
class ImageToCells(srcW: Int, srcH: Int, targetCols: Int, maxCells: Int = 20_000) {
    val cols: Int
    val rows: Int
    private val w = srcW
    private val h = srcH
    private val x0: IntArray
    private val x1: IntArray
    private val y0: IntArray
    private val y1: IntArray

    // Per kept frame: brightness-ish and colour for each cell, before the palette is known.
    private val lumFrames = ArrayList<FloatArray>()
    private val rgbFrames = ArrayList<IntArray>()

    init {
        var c = targetCols.coerceIn(16, 240)
        var r = max(4, (c.toFloat() * h / w).roundToInt())
        if (r > 160) { r = 160; c = max(16, (r.toFloat() * w / h).roundToInt()) }
        while (c * r > maxCells) { c = (c * 0.95f).toInt(); r = max(4, (c.toFloat() * h / w).roundToInt()) }
        cols = c
        rows = r
        x0 = IntArray(cols) { it * w / cols }
        x1 = IntArray(cols) { max(it * w / cols + 1, (it + 1) * w / cols) }
        y0 = IntArray(rows) { it * h / rows }
        y1 = IntArray(rows) { max(it * h / rows + 1, (it + 1) * h / rows) }
    }

    val frameCount: Int get() = lumFrames.size

    /** Averages one frame into cells; pixels is w*h ARGB. Transparent reads as the dark ground. */
    fun addFrame(pixels: IntArray) {
        val lum = FloatArray(cols * rows)
        val rgb = IntArray(cols * rows)
        for (r in 0 until rows) {
            val ya = y0[r]; val yb = min(h, y1[r])
            for (c in 0 until cols) {
                val xa = x0[c]; val xb = min(w, x1[c])
                var sr = 0L; var sg = 0L; var sb = 0L; var sa = 0L; var n = 0
                // Sample at most ~6x6 points a cell so big pictures stay quick.
                val sy = max(1, (yb - ya) / 6)
                val sx = max(1, (xb - xa) / 6)
                var y = ya
                while (y < yb) {
                    val o = y * w
                    var x = xa
                    while (x < xb) {
                        val p = pixels[o + x]
                        val a = (p ushr 24) and 0xff
                        sr += ((p shr 16) and 0xff) * a
                        sg += ((p shr 8) and 0xff) * a
                        sb += (p and 0xff) * a
                        sa += a
                        n++
                        x += sx
                    }
                    y += sy
                }
                val i = r * cols + c
                if (n == 0 || sa == 0L) { lum[i] = 0f; rgb[i] = 0; continue }
                // Premultiplied average: a half-transparent cell is half as bright.
                val cr = (sr / (255L * n)).toInt().coerceIn(0, 255)
                val cg = (sg / (255L * n)).toInt().coerceIn(0, 255)
                val cb = (sb / (255L * n)).toInt().coerceIn(0, 255)
                lum[i] = (0.2126f * cr + 0.7152f * cg + 0.0722f * cb) / 255f
                rgb[i] = (cr shl 16) or (cg shl 8) or cb
            }
        }
        lumFrames.add(lum)
        rgbFrames.add(rgb)
    }

    /** Builds the clip: glyphs by auto-levelled brightness, colours through a median-cut palette. */
    fun build(): Pair<FrameData, IntArray> {
        // Auto levels from the 2nd and 98th percentiles over every frame.
        val hist = IntArray(256)
        var total = 0
        for (lum in lumFrames) for (v in lum) { hist[(v * 255).toInt().coerceIn(0, 255)]++; total++ }
        fun pct(p: Float): Float {
            val target = (total * p).toInt()
            var acc = 0
            for (i in 0 until 256) { acc += hist[i]; if (acc > target) return i / 255f }
            return 1f
        }
        val lo = pct(0.02f)
        val hi = max(lo + 0.08f, pct(0.985f))
        val span = hi - lo

        val n = cols * rows
        val chars = ArrayList<CharArray>(lumFrames.size)
        val boosted = ArrayList<IntArray>(lumFrames.size)
        val colorHist = IntArray(32 * 32 * 32)
        for (f in lumFrames.indices) {
            val lum = lumFrames[f]
            val rgb = rgbFrames[f]
            val cs = CharArray(n)
            val out = IntArray(n)
            for (i in 0 until n) {
                // Levelled, then a gentle gamma so mid-tones get mid-sized dots.
                val y = Math.pow(((lum[i] - lo) / span).coerceIn(0f, 1f).toDouble(), 0.6).toFloat()
                val ch = when {
                    y < 0.12f -> ' '
                    y < 0.38f -> '·'
                    y < 0.64f -> '•'
                    else -> '●'
                }
                cs[i] = ch
                if (ch == ' ') continue
                // A dot covers only part of its cell: brighten it to make up, keeping its hue.
                val p = rgb[i]
                val r0 = (p shr 16) and 0xff
                val g0 = (p shr 8) and 0xff
                val b0 = p and 0xff
                val peak = max(1, max(r0, max(g0, b0)))
                val want = when (ch) { '·' -> 2.2f; '•' -> 1.6f; else -> 1.15f }
                val gain = min(want, 255f / peak).coerceAtLeast(1f)
                val r = (r0 * gain).roundToInt().coerceIn(0, 255)
                val g = (g0 * gain).roundToInt().coerceIn(0, 255)
                val b = (b0 * gain).roundToInt().coerceIn(0, 255)
                out[i] = (r shl 16) or (g shl 8) or b
                colorHist[((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)]++
            }
            chars.add(cs)
            boosted.add(out)
        }

        val palette = MedianCut.palette(colorHist, 63)
        // Index 0 is the ground; real colours start at 1.
        val full = IntArray(palette.size + 1)
        full[0] = GROUND
        System.arraycopy(palette, 0, full, 1, palette.size)
        val lookup = IntArray(32 * 32 * 32) { -1 }

        val builder = FrameBuilder(cols, rows, true, maxFrames = 1000)
        for (f in chars.indices) {
            val cs = chars[f]
            val rgb = boosted[f]
            val idx = ByteArray(n)
            for (i in 0 until n) {
                if (cs[i] == ' ') continue
                val p = rgb[i]
                val key = (((p shr 16) and 0xff) shr 3 shl 10) or (((p shr 8) and 0xff) shr 3 shl 5) or ((p and 0xff) shr 3)
                var k = lookup[key]
                if (k < 0) { k = 1 + nearest(palette, p); lookup[key] = k }
                idx[i] = k.toByte()
            }
            builder.addCells(cs, idx)
        }
        return builder.build() to full
    }

    private fun nearest(pal: IntArray, p: Int): Int {
        if (pal.isEmpty()) return 0
        val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
        var best = 0
        var bd = Int.MAX_VALUE
        for (i in pal.indices) {
            val q = pal[i]
            val dr = r - ((q shr 16) and 0xff)
            val dg = g - ((q shr 8) and 0xff)
            val db = b - (q and 0xff)
            val d = 3 * dr * dr + 4 * dg * dg + 2 * db * db
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    companion object {
        const val GROUND = 0x06070A
    }
}

/** Median-cut colour quantisation over a 15-bit (5:5:5) histogram. */
object MedianCut {
    private class Box(val colors: IntArray, val counts: IntArray) {
        val total = counts.sum()
        fun range(shift: Int): Int {
            var lo = 31; var hi = 0
            for (c in colors) { val v = (c shr shift) and 31; if (v < lo) lo = v; if (v > hi) hi = v }
            return hi - lo
        }
    }

    fun palette(hist: IntArray, max: Int): IntArray {
        val keys = ArrayList<Int>()
        for (i in hist.indices) if (hist[i] > 0) keys.add(i)
        if (keys.isEmpty()) return intArrayOf(0xE6E6E6)
        var boxes = mutableListOf(Box(keys.toIntArray(), IntArray(keys.size) { hist[keys[it]] }))
        while (boxes.size < max) {
            // Split the box with the most pixels times widest range.
            val box = boxes.filter { it.colors.size > 1 }.maxByOrNull { b ->
                b.total.toLong() * maxOf(b.range(10), b.range(5), b.range(0))
            } ?: break
            val shift = listOf(10, 5, 0).maxBy { box.range(it) }
            val order = box.colors.indices.sortedBy { (box.colors[it] shr shift) and 31 }
            val half = box.total / 2
            var acc = 0
            var cut = 1
            for ((k, idx) in order.withIndex()) {
                acc += box.counts[idx]
                if (acc >= half) { cut = (k + 1).coerceIn(1, order.size - 1); break }
            }
            val a = order.subList(0, cut)
            val b = order.subList(cut, order.size)
            boxes.remove(box)
            boxes.add(Box(IntArray(a.size) { box.colors[a[it]] }, IntArray(a.size) { box.counts[a[it]] }))
            boxes.add(Box(IntArray(b.size) { box.colors[b[it]] }, IntArray(b.size) { box.counts[b[it]] }))
        }
        return IntArray(boxes.size) { i ->
            val box = boxes[i]
            var r = 0L; var g = 0L; var b = 0L; var n = 0L
            for (k in box.colors.indices) {
                val c = box.colors[k]; val w = box.counts[k].toLong()
                r += (((c shr 10) and 31) * 8 + 4) * w
                g += (((c shr 5) and 31) * 8 + 4) * w
                b += ((c and 31) * 8 + 4) * w
                n += w
            }
            if (n == 0L) 0 else (((r / n).toInt().coerceIn(0, 255)) shl 16) or (((g / n).toInt().coerceIn(0, 255)) shl 8) or (b / n).toInt().coerceIn(0, 255)
        }
    }
}
