package app.homescii

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Point
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.WindowManager
import android.widget.RemoteViews
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns a widget's current clip into a loop of bitmaps inside a ViewFlipper. Once sent, the home
 * screen flips the frames on its own: nothing of ours runs while the widget animates, and it
 * stops by itself whenever the home screen isn't showing.
 */
object WidgetUpdater {
    private const val TAG = "homescii"
    private const val INK = 0xE6E6E6
    private const val CARD = 0x1E1F24

    private val exec = Executors.newSingleThreadExecutor()

    /** Draws the given widgets one after another off the main thread, then calls done. */
    fun updateAsync(ctx: Context, ids: IntArray, done: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        exec.execute {
            for (id in ids) safeUpdate(app, id)
            done?.invoke()
        }
    }

    fun run(task: () -> Unit) = exec.execute(task)

    fun safeUpdate(ctx: Context, id: Int) {
        try {
            update(ctx, id)
        } catch (t: Throwable) {
            Log.e(TAG, "widget $id", t)
            try { showMessage(ctx, id, "[couldn't draw this — tap to edit]") } catch (_: Throwable) {}
        }
    }

    fun update(ctx: Context, id: Int) {
        val cfg = Store.widget(ctx, id)
        val clipId = cfg?.currentClip()
        if (cfg == null || clipId == null) return showMessage(ctx, id, ctx.getString(R.string.widget_empty))
        val meta = Store.clipMeta(ctx, clipId) ?: return showMessage(ctx, id, "[this piece is missing — tap to pick another]")
        val data = Store.frames(ctx, clipId) ?: return showMessage(ctx, id, "[this piece is missing — tap to pick another]")
        val mgr = AppWidgetManager.getInstance(ctx)
        val dm = ctx.resources.displayMetrics

        // The widget's size, as the home screen last reported it (portrait: min width x max height).
        val opts = mgr.getAppWidgetOptions(id)
        var wDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        var hDp = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        if (wDp <= 0 || hDp <= 0) { wDp = 300; hDp = 140 }
        val card = cfg.bg == "card"
        val padDp = if (card) 10 else 0
        val availW = max(24f, (wDp - 2 * padDp) * dm.density)
        val availH = max(24f, (hDp - 2 * padDp) * dm.density)

        val cols = data.cols
        val rows = data.rows
        val cell = meta.optInt("cell", 2).coerceIn(1, 2)
        val aspect = cols.toFloat() / (rows * cell)
        var fitW: Float
        var fitH: Float
        if (availW / availH > aspect) { fitH = availH; fitW = fitH * aspect } else { fitW = availW; fitH = fitW / aspect }
        if (fitW > 1600f) { fitH *= 1600f / fitW; fitW = 1600f }

        val palette = paletteOf(meta)
        val colour = palette != null
        val ground = if (colour && card) Store.parseColor(meta.optString("ground", ""), 0x000000) else null
        val config = when {
            !colour -> Bitmap.Config.ALPHA_8
            ground != null -> Bitmap.Config.RGB_565
            else -> Bitmap.Config.ARGB_8888
        }
        val bpp = when (config) { Bitmap.Config.ALPHA_8 -> 1; Bitmap.Config.RGB_565 -> 2; else -> 4 }
        val fullBytes = (fitW * fitH).toLong() * bpp
        val budget = budgetBytes(ctx)
        val fps = meta.optDouble("fps", 0.0).toFloat()
        val plan = Planner.plan(
            data.count, fps, meta.optBoolean("exact", false), fullBytes, budget,
            Quality.of(cfg.quality),
        ) { a, b -> data.similarity(a, b) }

        // Bitmap size: whole pixels per cell where possible, never below one pixel a cell.
        val bw = max(cols, (fitW * plan.scale).roundToInt())
        val bh = max(rows, (bw.toFloat() / cols * cell * rows).roundToInt())
        val renderer = CellRenderer(ctx)
        val bitmaps = ArrayList<Bitmap>(plan.frames)
        for (k in 0 until plan.frames) {
            val src = min(data.count - 1, k * plan.stride)
            val bmp = Bitmap.createBitmap(bw, bh, config)
            renderer.render(data, src, bmp, palette, if (colour) INK else 0xFFFFFF, ground)
            bitmaps.add(bmp)
        }
        Log.i(TAG, "widget $id: ${meta.optString("name")} ${plan.frames}f x${plan.stride} ${bw}x$bh $config seam=${plan.seam}")

        val cardColor = if (colour) Store.parseColor(meta.optString("ground", ""), CARD) else CARD
        var frames: List<Bitmap> = bitmaps
        var interval = plan.intervalMs
        // If the home screen refuses the update as too big, halve the frames and try again.
        for (attempt in 0 until 5) {
            val views = build(ctx, cfg, frames, interval, !colour, cardColor, (padDp * dm.density).roundToInt())
            try {
                mgr.updateAppWidget(id, views)
                return
            } catch (e: Exception) {
                Log.w(TAG, "update refused with ${frames.size} frames: ${e.message}")
                if (frames.size <= 1) throw e
                frames = frames.filterIndexed { i, _ -> i % 2 == 0 }
                interval *= 2
            }
        }
    }

    private fun build(
        ctx: Context, cfg: WidgetConfig, frames: List<Bitmap>, intervalMs: Int,
        mono: Boolean, cardColor: Int, padPx: Int,
    ): RemoteViews {
        val pkg = ctx.packageName
        val root = RemoteViews(pkg, R.layout.widget_root)
        root.setViewVisibility(R.id.msg, View.GONE)
        applyCard(root, cfg, cardColor)
        root.setViewPadding(R.id.flipper, padPx, padPx, padPx, padPx)
        root.removeAllViews(R.id.flipper)
        for (bmp in frames) {
            val child = RemoteViews(pkg, R.layout.widget_frame)
            child.setImageViewBitmap(R.id.frame, bmp)
            // One-ink pieces are alpha masks; the home screen paints them in the ink colour.
            if (mono) child.setInt(R.id.frame, "setColorFilter", 0xFF000000.toInt() or INK)
            root.addView(R.id.flipper, child)
        }
        root.setInt(R.id.flipper, "setFlipInterval", intervalMs)
        root.setOnClickPendingIntent(R.id.root, editIntent(ctx, cfg.id))
        return root
    }

    private fun applyCard(root: RemoteViews, cfg: WidgetConfig, color: Int) {
        root.setViewVisibility(R.id.bg_round, View.GONE)
        root.setViewVisibility(R.id.bg_square, View.GONE)
        if (cfg.bg != "card" || cfg.opacity <= 0) return
        val v = if (cfg.rounded) R.id.bg_round else R.id.bg_square
        root.setViewVisibility(v, View.VISIBLE)
        root.setInt(v, "setColorFilter", 0xFF000000.toInt() or color)
        root.setInt(v, "setImageAlpha", (cfg.opacity * 255 / 100).coerceIn(0, 255))
    }

    fun showMessage(ctx: Context, id: Int, text: String) {
        val root = RemoteViews(ctx.packageName, R.layout.widget_root)
        root.removeAllViews(R.id.flipper)
        root.setViewVisibility(R.id.msg, View.VISIBLE)
        root.setTextViewText(R.id.msg, text)
        root.setTextViewTextSize(R.id.msg, TypedValue.COMPLEX_UNIT_SP, 13f)
        applyCard(root, WidgetConfig(id, emptyList(), opacity = 90), CARD)
        root.setOnClickPendingIntent(R.id.root, editIntent(ctx, id))
        AppWidgetManager.getInstance(ctx).updateAppWidget(id, root)
    }

    fun editIntent(ctx: Context, id: Int): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .setData(Uri.parse("homescii://widget/$id"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return PendingIntent.getActivity(ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun paletteOf(meta: JSONObject): IntArray? {
        val arr = meta.optJSONArray("palette") ?: return null
        if (arr.length() == 0) return null
        return IntArray(arr.length()) { Store.parseColor(arr.optString(it), 0xE6E6E6) }
    }

    /**
     * Android refuses widget updates whose bitmaps add up to more than 1.5 screens of ARGB pixels
     * (6 bytes a screen pixel). Stay well under it.
     */
    fun budgetBytes(ctx: Context): Long {
        val wm = ctx.getSystemService(WindowManager::class.java)
        var sw = 1080
        var sh = 2400
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val b = wm.maximumWindowMetrics.bounds
                sw = b.width(); sh = b.height()
            } else {
                val p = Point()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealSize(p)
                sw = p.x; sh = p.y
            }
        } catch (_: Exception) {}
        val limit = 6L * max(sw, 480) * max(sh, 800)
        return (limit * 0.7).toLong().coerceIn(4_000_000L, 24_000_000L)
    }
}
