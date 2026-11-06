package app.homescii

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream

class CoreTest {
    private fun res(name: String): ByteArray = javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()

    private fun checkGif(name: String) {
        val expected = DataInputStream(ByteArrayInputStream(res("$name.rgba")))
        val w = expected.readInt(); val h = expected.readInt(); val n = expected.readInt()
        val dec = GifDecoder(res(name))
        assertEquals(n, dec.frameCount())
        var f = 0
        var mismatches = 0
        dec.decode { px, _, _ ->
            assertEquals(w, dec.width); assertEquals(h, dec.height)
            for (i in 0 until w * h) {
                val r = expected.readUnsignedByte(); val g = expected.readUnsignedByte()
                val b = expected.readUnsignedByte(); val a = expected.readUnsignedByte()
                val p = px[i]
                val pa = (p ushr 24) and 0xff
                if (a == 0 && pa == 0) continue
                val same = pa == a && ((p shr 16) and 0xff) == r && ((p shr 8) and 0xff) == g && (p and 0xff) == b
                if (!same) mismatches++
            }
            f++
            true
        }
        assertEquals(n, f)
        assertEquals("pixels differing from PIL in $name", 0, mismatches)
    }

    @Test fun gifAnimatedInterlaced() = checkGif("anim.gif")

    @Test fun gifTransparencyDisposal() = checkGif("trans.gif")

    @Test fun gifDuration() {
        assertEquals(400, GifDecoder(res("anim.gif")).duration())
    }

    @Test fun gifToDots() {
        val c = GifClip.fromGif(res("anim.gif"), 40, 1f)
        assertTrue(c.exact)
        assertTrue(c.data.count >= 2)
        assertTrue(c.palette.size in 2..64)
        assertEquals(c.data.cols * c.data.rows, c.data.cells)
        // Some dots, some ground.
        val chars = c.data.chars.toSet()
        assertTrue(chars.contains(' '))
        assertTrue(chars.any { it == '●' || it == '•' })
        // Every colour index is inside the palette.
        assertTrue(c.data.colors!!.all { (it.toInt() and 0xff) < c.palette.size })
    }

    @Test fun frameDataRoundTrip() {
        val b = FrameBuilder(4, 2, true)
        b.addText("ab█d\nefgh", byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        b.addText("abcd\nef", null)
        val d = b.build()
        val out = ByteArrayOutputStream()
        d.write(out)
        val back = FrameData.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(2, back.count)
        assertEquals('█', back.char(0, 2))
        assertEquals(' ', back.char(1, 7))
        assertEquals(8, back.color(0, 7))
        assertEquals(0, back.color(1, 0))
        assertTrue(back.similarity(0, 1) < 1f)
        assertEquals(1f, back.similarity(0, 0))
    }

    @Test fun plannerFitsBudgetAndFindsSeam() {
        // A 90-frame clip at 15 fps whose frame 44 matches frame 0.
        val sim = { a: Int, b: Int -> if (a == 0 && b == 44) 1f else 0.5f }
        val full = 940L * 470 * 2
        val budget = 12_000_000L
        val p = Planner.plan(90, 15f, false, full, budget, Quality.BALANCED, sim)
        assertTrue("fits", p.frames * full * p.scale * p.scale <= budget * 1.001)
        assertEquals(44, p.frames * p.stride)
        assertEquals(1f, p.seam)
        // An exact loop of 48 frames keeps every frame when it fits.
        val e = Planner.plan(48, 15f, true, 400L * 300, 30_000_000L, Quality.LONG) { _, _ -> 0f }
        assertEquals(48, e.frames)
        assertEquals(1f, e.seam)
        // A still is one frame.
        assertEquals(1, Planner.plan(1, 0f, true, 1000, 1_000_000, Quality.SHARP) { _, _ -> 1f }.frames)
    }

    @Test fun plannerShrinksBeforeGoingTooShort() {
        val full = 1000L * 500 * 4
        val p = Planner.plan(90, 15f, false, full, 6_000_000L, Quality.SHARP) { _, _ -> 0.9f }
        assertTrue(p.frames >= 8)
        assertTrue(p.frames * full * p.scale * p.scale <= 6_000_000L * 1.001)
    }
}
