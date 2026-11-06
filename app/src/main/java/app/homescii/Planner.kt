package app.homescii

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A widget's loop is a strip of bitmaps the home screen flips through by itself. Android caps the
 * bitmap memory one widget may send, so a loop trades sharpness (bitmap scale) against length
 * (frame count). The quality setting says which way to lean.
 */
enum class Quality(val key: String, val targetSec: Float, val minScale: Float) {
    SHARP("sharp", 1.6f, 0.95f),
    BALANCED("balanced", 3.2f, 0.6f),
    LONG("long", 5.5f, 0.4f);

    companion object {
        fun of(key: String?): Quality = values().firstOrNull { it.key == key } ?: BALANCED
    }
}

/**
 * stride: take every stride-th stored frame; frames: how many bitmaps; scale: bitmap size against
 * the widget's own pixels; intervalMs: time each bitmap shows; seam: how alike the last-to-first
 * step is (1 = invisible).
 */
data class Plan(val stride: Int, val frames: Int, val scale: Float, val intervalMs: Int, val seam: Float)

object Planner {
    /** Fewest frames a moving loop may have before it gets smaller instead. */
    private const val MIN_FRAMES = 8

    /**
     * stored: frames on disk, at fps a second. exact: the piece repeats exactly, so the frame after
     * the last stored one is the first. fullFrameBytes: one bitmap at the widget's full pixel size.
     * budget: bitmap bytes allowed. sim(a, b): how alike stored frames a and b are.
     */
    fun plan(
        stored: Int,
        fps: Float,
        exact: Boolean,
        fullFrameBytes: Long,
        budget: Long,
        quality: Quality,
        sim: (Int, Int) -> Float,
    ): Plan {
        val full = max(1L, fullFrameBytes)
        if (stored <= 1 || fps <= 0f) {
            return Plan(1, 1, min(1f, sqrt(budget.toDouble() / full).toFloat()), 1000, 1f)
        }
        val availSec = stored / fps
        // A clip that repeats exactly is worth keeping whole: then its loop has no seam at all.
        val targetSec = if (exact) availSec else min(quality.targetSec, availSec)
        // Never slower than about 6 frames a second.
        val maxStride = max(1, min(3, (fps / 6f).toInt()))

        var stride = 1
        var frames = 0
        var scale = 0f
        for (s in 1..maxStride) {
            val usable = usableFrames(stored, s, exact)
            val need = ceil(targetSec * fps / s).toInt().coerceIn(2, usable)
            val sc = min(1f, sqrt(budget.toDouble() / (need.toDouble() * full)).toFloat())
            stride = s; frames = need; scale = sc
            if (sc >= quality.minScale) break
        }
        if (scale < quality.minScale) {
            // Too long for the budget even at the lowest frame rate: keep the scale, shorten the loop.
            val atMin = (budget.toDouble() / (full * quality.minScale * quality.minScale)).toInt()
            frames = max(min(MIN_FRAMES, usableFrames(stored, stride, exact)), min(frames, atMin))
            scale = min(1f, sqrt(budget.toDouble() / (frames.toDouble() * full)).toFloat())
        }

        // Look for the best place to cut: a loop ends well when the frame after its last looks like its first.
        val usable = usableFrames(stored, stride, exact)
        val maxL = frames.coerceIn(2, usable)
        val minL = max(2, ceil(maxL * 0.65).toInt())
        var bestL = maxL
        var bestSim = -1f
        for (l in maxL downTo minL) {
            val next = l * stride
            val s = when {
                exact && next == stored -> 1f
                next < stored -> sim(0, next)
                else -> continue
            }
            // Prefer longer loops unless a shorter one closes clearly better.
            if (s > bestSim + 0.01f) { bestSim = s; bestL = l }
            if (s >= 0.999f) break
        }
        if (bestSim < 0f) bestSim = 0f
        val finalScale = min(1f, sqrt(budget.toDouble() / (bestL.toDouble() * full)).toFloat())
        val interval = (1000f * stride / fps).toInt().coerceAtLeast(33)
        return Plan(stride, bestL, finalScale, interval, bestSim)
    }

    /** Frames a loop at this stride can use and still have a stored frame to compare its seam with. */
    private fun usableFrames(stored: Int, stride: Int, exact: Boolean): Int {
        val n = if (exact && stored % stride == 0) stored / stride else (stored - 1) / stride
        return max(2, n)
    }
}
