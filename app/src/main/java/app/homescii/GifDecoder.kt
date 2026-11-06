package app.homescii

/**
 * A small, complete GIF decoder: global and local colour tables, LZW, interlacing, transparency
 * and the three disposal methods. Each composited frame is handed to [onFrame] as ARGB pixels of
 * the whole logical screen, with its start time and duration; the array is reused, so copy what
 * you keep. Return false from [onFrame] to stop early.
 */
class GifDecoder(private val data: ByteArray) {
    var width = 0
        private set
    var height = 0
        private set

    private var pos = 0

    class Format(msg: String) : Exception(msg)

    /** Total play time in ms of one pass, found without decoding pixels. */
    fun duration(): Int {
        var total = 0
        var frames = 0
        scan { delay -> total += delay; frames++ }
        return if (frames == 0) 0 else total
    }

    fun frameCount(): Int {
        var n = 0
        scan { n++ }
        return n
    }

    private fun scan(onImage: (Int) -> Unit) {
        pos = 0
        readHeader()
        var delay = 100
        while (pos < data.size) {
            when (u8()) {
                0x21 -> {
                    val label = u8()
                    if (label == 0xF9) {
                        val size = u8()
                        val start = pos
                        u8() // packed
                        delay = fixDelay(u16() * 10)
                        pos = start + size
                        skipSubBlocks()
                    } else skipSubBlocks()
                }
                0x2C -> {
                    pos += 8
                    val packed = u8()
                    if (packed and 0x80 != 0) pos += 3 * (1 shl ((packed and 7) + 1))
                    pos++ // LZW min code size
                    skipSubBlocks()
                    onImage(delay)
                    delay = 100
                }
                0x3B -> return
                else -> return
            }
        }
    }

    fun decode(onFrame: (pixels: IntArray, startMs: Int, durationMs: Int) -> Boolean) {
        pos = 0
        val gct = readHeader()
        val canvas = IntArray(width * height) // transparent black
        var previous: IntArray? = null
        var delay = 100
        var disposal = 0
        var transparent = -1
        var time = 0
        // Region and disposal of the frame before, applied before the next is drawn.
        var lastDisposal = 0
        var lx = 0; var ly = 0; var lw = 0; var lh = 0

        while (pos < data.size) {
            when (u8()) {
                0x21 -> {
                    val label = u8()
                    if (label == 0xF9) {
                        val size = u8()
                        val start = pos
                        val packed = u8()
                        disposal = (packed shr 2) and 7
                        delay = fixDelay(u16() * 10)
                        val ti = u8()
                        transparent = if (packed and 1 != 0) ti else -1
                        pos = start + size
                        skipSubBlocks()
                    } else skipSubBlocks()
                }
                0x2C -> {
                    // Dispose of the previous frame first.
                    when (lastDisposal) {
                        2 -> clearRect(canvas, lx, ly, lw, lh)
                        3 -> previous?.let { System.arraycopy(it, 0, canvas, 0, canvas.size) }
                    }
                    val ix = u16(); val iy = u16(); val iw = u16(); val ih = u16()
                    val packed = u8()
                    val lct = if (packed and 0x80 != 0) readColorTable(1 shl ((packed and 7) + 1)) else null
                    val interlaced = packed and 0x40 != 0
                    val table = lct ?: gct ?: IntArray(256) { 0xFF000000.toInt() or (it * 0x010101) }
                    val minCode = u8()
                    val indices = lzw(minCode, iw * ih)

                    if (disposal == 3) previous = canvas.copyOf()
                    draw(canvas, indices, table, transparent, ix, iy, iw, ih, interlaced)
                    if (!onFrame(canvas, time, delay)) return
                    time += delay
                    lastDisposal = disposal
                    lx = ix; ly = iy; lw = iw; lh = ih
                    delay = 100; disposal = 0; transparent = -1
                }
                0x3B -> return
                else -> return
            }
        }
    }

    private var bgIndexValue = -1

    private fun readHeader(): IntArray? {
        if (data.size < 13) throw Format("too short")
        val sig = String(data, 0, 6, Charsets.US_ASCII)
        if (sig != "GIF87a" && sig != "GIF89a") throw Format("not a gif")
        pos = 6
        width = u16()
        height = u16()
        if (width <= 0 || height <= 0 || width.toLong() * height > 16_000_000L) throw Format("bad size")
        val packed = u8()
        bgIndexValue = u8()
        u8() // aspect
        return if (packed and 0x80 != 0) readColorTable(1 shl ((packed and 7) + 1)) else null
    }

    private fun readColorTable(n: Int): IntArray {
        val t = IntArray(256)
        for (i in 0 until n) {
            val r = u8(); val g = u8(); val b = u8()
            t[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return t
    }

    private fun draw(
        canvas: IntArray, idx: ByteArray, table: IntArray, transparent: Int,
        ix: Int, iy: Int, iw: Int, ih: Int, interlaced: Boolean,
    ) {
        var pass = 0
        var inc = 8
        var line = 0
        for (row in 0 until ih) {
            val srcRow = row
            val dstRow = if (interlaced) {
                // Passes start at rows 0, 4, 2, 1; a short image may have nothing in some of them.
                while (line >= ih && pass < 3) {
                    pass++
                    when (pass) {
                        1 -> { line = 4; inc = 8 }
                        2 -> { line = 2; inc = 4 }
                        else -> { line = 1; inc = 2 }
                    }
                }
                val r = line
                line += inc
                r
            } else row
            val y = iy + dstRow
            if (y < 0 || y >= height || dstRow >= ih) continue
            val so = srcRow * iw
            val dOff = y * width
            for (col in 0 until iw) {
                val x = ix + col
                if (x >= width) break
                val ci = idx[so + col].toInt() and 0xff
                if (ci == transparent) continue
                canvas[dOff + x] = table[ci]
            }
        }
    }

    private fun clearRect(canvas: IntArray, x: Int, y: Int, w: Int, h: Int) {
        for (r in y until minOf(y + h, height)) {
            val o = r * width
            for (c in x until minOf(x + w, width)) canvas[o + c] = 0
        }
    }

    /** Decodes one image's LZW data into npix palette indices (short data is padded with 0). */
    private fun lzw(minCodeSize: Int, npix: Int): ByteArray {
        val out = ByteArray(npix)
        if (minCodeSize < 1 || minCodeSize > 11) { skipSubBlocks(); return out }
        val clear = 1 shl minCodeSize
        val eoi = clear + 1
        val prefix = ShortArray(4096)
        val suffix = ByteArray(4096)
        val stack = ByteArray(4097)
        var codeSize = minCodeSize + 1
        var codeMask = (1 shl codeSize) - 1
        var available = clear + 2
        var oldCode = -1
        var first = 0
        var top = 0
        var outPos = 0
        for (i in 0 until clear) { prefix[i] = 0; suffix[i] = i.toByte() }

        var bits = 0
        var datum = 0
        var blockLeft = 0
        var terminated = false

        outer@ while (outPos < npix) {
            // Fill bits from sub-blocks.
            while (bits < codeSize) {
                if (blockLeft == 0) {
                    if (pos >= data.size) break@outer
                    blockLeft = u8()
                    if (blockLeft == 0) { terminated = true; break@outer }
                }
                if (pos >= data.size) break@outer
                datum = datum or (u8() shl bits)
                bits += 8
                blockLeft--
            }
            val code = datum and codeMask
            datum = datum ushr codeSize
            bits -= codeSize

            if (code == clear) {
                codeSize = minCodeSize + 1
                codeMask = (1 shl codeSize) - 1
                available = clear + 2
                oldCode = -1
                continue
            }
            if (code == eoi) break
            if (oldCode == -1) {
                if (code >= clear) break
                out[outPos++] = suffix[code]
                oldCode = code
                first = code
                continue
            }
            var inCode = code
            var c = code
            if (c >= available) {
                // KwKwK case
                stack[top++] = first.toByte()
                c = oldCode
            }
            while (c >= clear) {
                if (top >= stack.size - 1 || c >= 4096) break
                stack[top++] = suffix[c]
                c = prefix[c].toInt()
            }
            first = suffix[c].toInt() and 0xff
            stack[top++] = first.toByte()
            if (available < 4096) {
                prefix[available] = oldCode.toShort()
                suffix[available] = first.toByte()
                available++
                if (available and codeMask == 0 && available < 4096) {
                    codeSize++
                    codeMask = (1 shl codeSize) - 1
                }
            }
            oldCode = inCode
            while (top > 0 && outPos < npix) out[outPos++] = stack[--top]
            top = 0
        }
        // Skip what is left of this image's data, unless its terminator was already read.
        if (!terminated) {
            if (blockLeft > 0) pos = minOf(data.size, pos + blockLeft)
            skipSubBlocks()
        }
        return out
    }

    private fun skipSubBlocks() {
        while (pos < data.size) {
            val n = u8()
            if (n == 0) return
            pos += n
        }
    }

    private fun u8(): Int = if (pos < data.size) data[pos++].toInt() and 0xff else { pos++; 0 }
    private fun u16(): Int { val a = u8(); val b = u8(); return a or (b shl 8) }

    private fun fixDelay(ms: Int): Int = if (ms < 20) 100 else ms
}
