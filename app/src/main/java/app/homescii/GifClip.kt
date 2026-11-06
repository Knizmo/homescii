package app.homescii

import kotlin.math.max
import kotlin.math.roundToInt

/** A converted picture, ready to be saved as a clip. */
class Converted(
    val data: FrameData,
    val palette: IntArray,
    val fps: Float,
    val exact: Boolean,
)

object GifClip {
    /** Longest stretch of a GIF kept, in play time (ms). Shorter GIFs keep their whole loop. */
    const val MAX_PLAY_MS = 6000

    fun isGif(bytes: ByteArray): Boolean =
        bytes.size > 6 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()

    /**
     * Samples the GIF at an even frame rate (its own rate times speed, between 6 and 15 a second) and
     * converts each sample to dots. A GIF that loops within six seconds of play is kept whole, so its
     * loop on the widget is seamless.
     */
    fun fromGif(bytes: ByteArray, cols: Int, speed: Float, progress: (Float) -> Unit = {}): Converted {
        val dec = GifDecoder(bytes)
        val total = dec.duration()
        val count = dec.frameCount()
        if (count <= 1 || total <= 0) {
            var first: IntArray? = null
            dec.decode { px, _, _ -> first = px.copyOf(); false }
            val px = first ?: throw GifDecoder.Format("no image in gif")
            return fromPixels(dec.width, dec.height, px, cols)
        }
        val sp = speed.coerceIn(0.25f, 4f)
        val native = 1000f * count / total
        val fpsGuess = (native * sp).coerceIn(6f, 15f)
        val playMs = total / sp
        val exact = playMs <= MAX_PLAY_MS
        val frames: Int
        val fps: Float
        if (exact) {
            frames = max(2, (playMs * fpsGuess / 1000f).roundToInt())
            fps = frames * 1000f / playMs
        } else {
            fps = fpsGuess
            frames = (MAX_PLAY_MS * fps / 1000f).roundToInt()
        }
        val conv = ImageToCells(dec.width, dec.height, cols)
        var k = 0
        fun gifTime(i: Int): Float = i * 1000f * sp / fps
        dec.decode { px, start, dur ->
            while (k < frames && gifTime(k) < start + dur) {
                conv.addFrame(px)
                k++
                progress(0.9f * k / frames)
            }
            k < frames
        }
        if (conv.frameCount == 0) throw GifDecoder.Format("no frames decoded")
        // Rounding can leave the last sample past the final frame: hold it.
        val last = conv.frameCount
        if (last < frames) {
            var lastPx: IntArray? = null
            dec.decode { px, _, _ -> lastPx = px.copyOf(); true }
            lastPx?.let { px -> repeat(frames - last) { conv.addFrame(px) } }
        }
        val (data, palette) = conv.build()
        progress(1f)
        return Converted(data, palette, fps, exact)
    }

    fun fromPixels(w: Int, h: Int, pixels: IntArray, cols: Int): Converted {
        val conv = ImageToCells(w, h, cols)
        conv.addFrame(pixels)
        val (data, palette) = conv.build()
        return Converted(data, palette, 0f, true)
    }
}
