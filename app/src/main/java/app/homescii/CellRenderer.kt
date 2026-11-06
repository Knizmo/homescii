package app.homescii

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Typeface
import kotlin.math.roundToInt

/**
 * Draws one frame of cells into a bitmap the way ascii.rest draws a piece on a canvas: each
 * character centred in its cell, font size = cell width / 0.6, glyphs kept inside their row.
 * Block elements (▀▄█▌░▒▓ quadrants, eighths) are drawn as exact rectangles so they tile.
 */
class CellRenderer(ctx: Context) {
    private val face: Typeface = try {
        Typeface.createFromAsset(ctx.assets, "fonts/jbm.ttf")
    } catch (e: Exception) {
        Typeface.MONOSPACE
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = face
        textAlign = Paint.Align.LEFT
    }
    private val fill = Paint().apply { isAntiAlias = false }

    /**
     * palette: colours by index (0xRRGGBB) for a coloured clip, or null to draw everything in ink.
     * ground: colour behind the art, or null for transparent.
     */
    fun render(data: FrameData, frame: Int, bmp: Bitmap, palette: IntArray?, ink: Int, ground: Int?) {
        val canvas = Canvas(bmp)
        val bw = bmp.width
        val bh = bmp.height
        val cols = data.cols
        val rows = data.rows
        val cw = bw.toFloat() / cols
        val ch = bh.toFloat() / rows
        if (ground != null) canvas.drawColor(0xFF000000.toInt() or ground) else canvas.drawColor(0, PorterDuff.Mode.CLEAR)

        text.textSize = cw / 0.6f
        val fm = text.fontMetrics
        val baseOff = -(fm.ascent + fm.descent) / 2f
        val xs = IntArray(cols + 1) { (it * cw).roundToInt() }
        val ys = IntArray(rows + 1) { (it * ch).roundToInt() }
        val row = CharArray(cols)
        val base = frame * data.cells

        for (r in 0 until rows) {
            val y0 = ys[r]
            val y1 = ys[r + 1]
            if (y1 <= y0) continue
            val baseline = (y0 + y1) / 2f + baseOff
            canvas.save()
            canvas.clipRect(0f, y0.toFloat(), bw.toFloat(), y1.toFloat())
            var runStart = -1
            var runColor = 0
            val o = base + r * cols
            for (c in 0 until cols) row[c] = data.chars[o + c]

            fun flush(end: Int) {
                if (runStart >= 0) {
                    text.color = 0xFF000000.toInt() or runColor
                    canvas.drawText(row, runStart, end - runStart, xs[runStart].toFloat(), baseline, text)
                    runStart = -1
                }
            }

            for (c in 0 until cols) {
                val glyph = row[c]
                if (glyph == ' ') { flush(c); continue }
                val color = colorAt(data, frame, r * cols + c, palette, ink)
                val code = glyph.code
                if (code in 0x2580..0x259F) {
                    flush(c)
                    block(canvas, code, xs[c], y0, xs[c + 1], y1, color)
                    continue
                }
                if (runStart >= 0 && color != runColor) flush(c)
                if (runStart < 0) { runStart = c; runColor = color }
            }
            flush(cols)
            canvas.restore()
        }
    }

    private fun colorAt(data: FrameData, frame: Int, cell: Int, palette: IntArray?, ink: Int): Int {
        if (palette == null || palette.isEmpty()) return ink and 0xFFFFFF
        val i = data.color(frame, cell)
        return (if (i < palette.size) palette[i] else palette[0]) and 0xFFFFFF
    }

    private fun rect(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, alpha: Int = 255) {
        fill.color = (alpha shl 24) or (color and 0xFFFFFF)
        canvas.drawRect(x0, y0, x1, y1, fill)
    }

    private fun block(canvas: Canvas, code: Int, xa: Int, ya: Int, xb: Int, yb: Int, color: Int) {
        val x0 = xa.toFloat(); val y0 = ya.toFloat(); val x1 = xb.toFloat(); val y1 = yb.toFloat()
        val w = x1 - x0
        val h = y1 - y0
        val xm = ((xa + xb) / 2f).roundToInt().toFloat()
        val ym = ((ya + yb) / 2f).roundToInt().toFloat()
        when (code) {
            0x2580 -> rect(canvas, x0, y0, x1, ym, color) // ▀
            in 0x2581..0x2587 -> { // ▁..▇ lower eighths
                val k = code - 0x2580
                rect(canvas, x0, (y1 - h * k / 8f).roundToInt().toFloat(), x1, y1, color)
            }
            0x2588 -> rect(canvas, x0, y0, x1, y1, color) // █
            in 0x2589..0x258F -> { // ▉..▏ left eighths
                val k = 0x2590 - code
                rect(canvas, x0, y0, (x0 + w * k / 8f).roundToInt().toFloat(), y1, color)
            }
            0x2590 -> rect(canvas, xm, y0, x1, y1, color) // ▐
            0x2591 -> rect(canvas, x0, y0, x1, y1, color, 64) // ░
            0x2592 -> rect(canvas, x0, y0, x1, y1, color, 128) // ▒
            0x2593 -> rect(canvas, x0, y0, x1, y1, color, 192) // ▓
            0x2594 -> rect(canvas, x0, y0, x1, (y0 + h / 8f).roundToInt().toFloat(), color) // ▔
            0x2595 -> rect(canvas, (x1 - w / 8f).roundToInt().toFloat(), y0, x1, y1, color) // ▕
            else -> { // quadrants ▖..▟
                val q = QUADS[code - 0x2596]
                if (q and 1 != 0) rect(canvas, x0, y0, xm, ym, color)
                if (q and 2 != 0) rect(canvas, xm, y0, x1, ym, color)
                if (q and 4 != 0) rect(canvas, x0, ym, xm, y1, color)
                if (q and 8 != 0) rect(canvas, xm, ym, x1, y1, color)
            }
        }
    }

    companion object {
        // Bits: 1 upper left, 2 upper right, 4 lower left, 8 lower right; for U+2596..U+259F.
        private val QUADS = intArrayOf(4, 8, 1, 13, 9, 7, 11, 2, 6, 14)
    }
}
