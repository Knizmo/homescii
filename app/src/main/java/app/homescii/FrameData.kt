package app.homescii

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * The frames of one clip as a grid of character cells, the same shape an ascii.rest piece draws:
 * every frame is exactly cols x rows characters, and coloured clips carry one palette index a cell.
 *
 * On disk (inside gzip): "HSC1", cols, rows, hasColor, then for each frame its chars as UTF-16
 * followed by its colour bytes when it has colour. The frame count follows from the length.
 */
class FrameData(
    val cols: Int,
    val rows: Int,
    val count: Int,
    val chars: CharArray,
    val colors: ByteArray?,
) {
    val cells: Int get() = cols * rows

    fun char(frame: Int, cell: Int): Char = chars[frame * cells + cell]

    fun color(frame: Int, cell: Int): Int = colors?.let { it[frame * cells + cell].toInt() and 0xff } ?: 0

    /** Share of cells that look the same in frames a and b: 1 for identical frames. */
    fun similarity(a: Int, b: Int): Float {
        if (a == b) return 1f
        if (a !in 0 until count || b !in 0 until count) return 0f
        val oa = a * cells
        val ob = b * cells
        var same = 0
        val col = colors
        for (i in 0 until cells) {
            val ca = chars[oa + i]
            val cb = chars[ob + i]
            if (ca == cb && (ca == ' ' || col == null || col[oa + i] == col[ob + i])) same++
        }
        return same.toFloat() / cells
    }

    fun write(out: OutputStream) {
        val d = DataOutputStream(out)
        d.writeBytes("HSC1")
        d.writeInt(cols)
        d.writeInt(rows)
        d.writeByte(if (colors != null) 1 else 0)
        val n = cells
        val buf = ByteArray(n * 2)
        for (f in 0 until count) {
            val o = f * n
            for (i in 0 until n) {
                val c = chars[o + i].code
                buf[2 * i] = (c shr 8).toByte()
                buf[2 * i + 1] = c.toByte()
            }
            d.write(buf)
            colors?.let { d.write(it, o, n) }
        }
        d.flush()
    }

    companion object {
        fun read(input: InputStream): FrameData {
            val d = DataInputStream(input)
            val magic = ByteArray(4)
            d.readFully(magic)
            require(String(magic, Charsets.US_ASCII) == "HSC1") { "not a homescii clip" }
            val cols = d.readInt()
            val rows = d.readInt()
            val hasColor = d.readByte().toInt() == 1
            val n = cols * rows
            require(n in 1..400_000) { "bad clip size" }
            val charChunks = ArrayList<CharArray>()
            val colorChunks = ArrayList<ByteArray>()
            val buf = ByteArray(n * 2)
            while (true) {
                try {
                    d.readFully(buf)
                } catch (e: EOFException) {
                    break
                }
                val cs = CharArray(n)
                for (i in 0 until n) cs[i] = (((buf[2 * i].toInt() and 0xff) shl 8) or (buf[2 * i + 1].toInt() and 0xff)).toChar()
                charChunks.add(cs)
                if (hasColor) {
                    val cb = ByteArray(n)
                    d.readFully(cb)
                    colorChunks.add(cb)
                }
            }
            val count = charChunks.size
            require(count > 0) { "clip has no frames" }
            val chars = CharArray(count * n)
            charChunks.forEachIndexed { f, cs -> System.arraycopy(cs, 0, chars, f * n, n) }
            val colors = if (hasColor) ByteArray(count * n).also { all ->
                colorChunks.forEachIndexed { f, cb -> System.arraycopy(cb, 0, all, f * n, n) }
            } else null
            return FrameData(cols, rows, count, chars, colors)
        }
    }
}

/** Collects frames one at a time, as the page sends them, before they are written. */
class FrameBuilder(val cols: Int, val rows: Int, val hasColor: Boolean, private val maxFrames: Int = 120) {
    private val n = cols * rows
    private val charFrames = ArrayList<CharArray>()
    private val colorFrames = ArrayList<ByteArray>()

    val size: Int get() = charFrames.size

    /** text: rows lines (newlines optional) of cols characters; short lines are padded with spaces. */
    fun addText(text: String, colors: ByteArray?) {
        if (charFrames.size >= maxFrames) return
        val cs = CharArray(n) { ' ' }
        var r = 0
        var c = 0
        val wraps = text.indexOf('\n') < 0
        for (ch in text) {
            if (ch == '\n') {
                r++; c = 0
                if (r >= rows) break
                continue
            }
            if (ch == '\r') continue
            if (c < cols && r < rows) cs[r * cols + c] = if (ch.code < 32) ' ' else ch
            c++
            // Text without newlines wraps at cols.
            if (c >= cols && wraps) { r++; c = 0; if (r >= rows) break }
        }
        charFrames.add(cs)
        if (hasColor) colorFrames.add(if (colors != null && colors.size >= n) colors.copyOf(n) else ByteArray(n))
    }

    fun addCells(cs: CharArray, colors: ByteArray?) {
        if (charFrames.size >= maxFrames) return
        charFrames.add(cs.copyOf(n))
        if (hasColor) colorFrames.add(colors?.copyOf(n) ?: ByteArray(n))
    }

    fun build(): FrameData {
        val count = charFrames.size
        val chars = CharArray(count * n)
        charFrames.forEachIndexed { f, cs -> System.arraycopy(cs, 0, chars, f * n, n) }
        val colors = if (hasColor) ByteArray(count * n).also { all ->
            colorFrames.forEachIndexed { f, cb -> System.arraycopy(cb, 0, all, f * n, n) }
        } else null
        return FrameData(cols, rows, count, chars, colors)
    }
}
