package app.homescii

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

class AsciiWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        WidgetUpdater.updateAsync(ctx, ids) {
            Scheduler.reschedule(ctx)
            pending.finish()
        }
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: Bundle) {
        // Redraw only when the size really changed: some home screens report options often.
        val w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
        val h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
        val prefs = ctx.getSharedPreferences("sizes", Context.MODE_PRIVATE)
        val key = "$id"
        val now = "${w}x$h"
        if (prefs.getString(key, null) == now) return
        prefs.edit().putString(key, now).apply()
        val pending = goAsync()
        WidgetUpdater.updateAsync(ctx, intArrayOf(id)) { pending.finish() }
    }

    override fun onDeleted(ctx: Context, ids: IntArray) {
        val prefs = ctx.getSharedPreferences("sizes", Context.MODE_PRIVATE).edit()
        for (id in ids) {
            Store.deleteWidget(ctx, id)
            prefs.remove("$id")
        }
        prefs.apply()
        val pending = goAsync()
        WidgetUpdater.run {
            try { Store.gc(ctx) } catch (_: Exception) {}
            Scheduler.reschedule(ctx)
            pending.finish()
        }
    }
}
