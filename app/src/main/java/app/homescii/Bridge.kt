package app.homescii

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** What the page (window.HS) can ask of the phone. Called on a WebView thread, never the main one. */
class Bridge(private val act: MainActivity) {
    private val ctx = act.applicationContext
    private val building = ConcurrentHashMap<String, Pair<JSONObject, FrameBuilder>>()
    private val work = Executors.newSingleThreadExecutor()

    @JavascriptInterface
    fun context(): String {
        val mgr = AppWidgetManager.getInstance(ctx)
        val version = try { act.packageManager.getPackageInfo(act.packageName, 0).versionName } catch (_: Exception) { "" }
        return JSONObject()
            .put("mode", act.mode)
            .put("widgetId", act.widgetId)
            .put("pin", mgr.isRequestPinAppWidgetSupported)
            .put("version", version)
            .toString()
    }

    // ---- widgets ----

    @JavascriptInterface
    fun widgets(): String {
        val arr = JSONArray()
        for (id in Store.placedIds(ctx)) {
            val cfg = Store.widget(ctx, id)
            val o = JSONObject().put("id", id)
            if (cfg != null) {
                o.put("config", cfg.toJson())
                cfg.currentClip()?.let { c -> Store.clipMeta(ctx, c)?.let { o.put("clip", it) } }
            }
            arr.put(o)
        }
        return arr.toString()
    }

    @JavascriptInterface
    fun widget(id: Int): String = Store.widget(ctx, id)?.toJson()?.toString() ?: "null"

    @JavascriptInterface
    fun saveWidget(id: Int, json: String): String {
        val cfg = try { WidgetConfig.fromJson(JSONObject(json), id) } catch (e: Exception) { return "bad config" }
        val old = Store.widget(ctx, id)
        // Restart the playlist timer when its interval or pieces change.
        val keepTimer = old != null && old.rotate == cfg.rotate && old.clips == cfg.clips
        Store.saveWidget(ctx, cfg.copy(lastSwitch = if (keepTimer) old!!.lastSwitch else System.currentTimeMillis()))
        keepPieces(cfg.clips)
        WidgetUpdater.updateAsync(ctx, intArrayOf(id)) {
            Scheduler.reschedule(ctx)
            try { Store.gc(ctx) } catch (_: Exception) {}
            act.emit("saved", JSONObject().put("id", id).toString())
        }
        return "ok"
    }

    /** Keeps the source of every piece on these clips, so they can be edited offline later. */
    private fun keepPieces(clips: List<String>) {
        work.execute {
            for (c in clips) {
                val p = Store.clipMeta(ctx, c)?.optString("piece") ?: continue
                if (p.isNotEmpty()) try { Library.keep(ctx, p) } catch (_: Exception) {}
            }
        }
    }

    @JavascriptInterface
    fun finishConfigure(id: Int) {
        act.runOnUiThread { act.finishConfigured(id) }
    }

    /** Asks the home screen to place a new widget; the config waits until it says which id it got. */
    @JavascriptInterface
    fun pin(json: String): String {
        val mgr = AppWidgetManager.getInstance(ctx)
        if (!mgr.isRequestPinAppWidgetSupported) return "unsupported"
        val cfg = try { JSONObject(json) } catch (e: Exception) { return "bad config" }
        val token = "p" + java.lang.Long.toString(System.currentTimeMillis(), 36)
        Store.putPending(ctx, token, cfg)
        val arr = cfg.optJSONArray("clips")
        if (arr != null) keepPieces((0 until arr.length()).map { arr.optString(it) })
        val ok = mgr.requestPinAppWidget(ComponentName(ctx, AsciiWidget::class.java), null, Scheduler.pinnedCallback(ctx, token))
        return if (ok) "ok" else "unsupported"
    }

    // ---- clips: the page draws frames with ascii.rest and hands them over one by one ----

    @JavascriptInterface
    fun clipBegin(metaJson: String): String {
        val meta = JSONObject(metaJson)
        val cols = meta.getInt("cols")
        val rows = meta.getInt("rows")
        require(cols in 1..400 && rows in 1..400) { "bad size" }
        val hasColor = (meta.optJSONArray("palette")?.length() ?: 0) > 0
        val id = Store.newClipId()
        building[id] = meta to FrameBuilder(cols, rows, hasColor)
        return id
    }

    @JavascriptInterface
    fun clipFrame(id: String, text: String, colorsB64: String) {
        val (_, b) = building[id] ?: return
        val colors = if (b.hasColor && colorsB64.isNotEmpty()) Base64.decode(colorsB64, Base64.DEFAULT) else null
        b.addText(text, colors)
    }

    @JavascriptInterface
    fun clipEnd(id: String): String {
        val (meta, b) = building.remove(id) ?: return "null"
        if (b.size == 0) return "null"
        Store.saveClip(ctx, id, meta, b.build())
        return meta.toString()
    }

    @JavascriptInterface
    fun clip(id: String): String = Store.clipMeta(ctx, id)?.toString() ?: "null"

    // ---- your own GIFs and pictures ----

    @JavascriptInterface
    fun importImage(cols: Int, speed: Double) {
        act.runOnUiThread { act.pickImage(cols, speed.toFloat()) }
    }

    fun onPicked(uri: Uri, cols: Int, speed: Float) {
        act.emit("import-start", "{}")
        work.execute {
            try {
                var last = 0
                val meta = Importer.import(ctx, uri, cols, speed) { p ->
                    val pct = (p * 100).toInt()
                    if (pct >= last + 5) { last = pct; act.emit("import-progress", pct.toString()) }
                }
                act.emit("imported", meta.toString())
            } catch (t: Throwable) {
                act.emit("import-error", JSONObject.quote(t.message ?: "couldn't convert that file"))
            }
        }
    }

    // ---- small things ----

    @JavascriptInterface
    fun toast(msg: String) {
        act.runOnUiThread { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show() }
    }

    @JavascriptInterface
    fun openUrl(url: String) {
        if (!url.startsWith("https://")) return
        act.runOnUiThread { try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {} }
    }

    /** The app's system settings page: where ColorOS keeps "auto launch" and battery options. */
    @JavascriptInterface
    fun openAppSettings() {
        act.runOnUiThread {
            try {
                act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${act.packageName}")))
            } catch (_: Exception) {}
        }
    }

    @JavascriptInterface
    fun exit() {
        act.runOnUiThread { act.finish() }
    }
}
