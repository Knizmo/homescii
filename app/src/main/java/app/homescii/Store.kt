package app.homescii

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** One placed widget: its playlist of clips and how it looks. */
data class WidgetConfig(
    val id: Int,
    val clips: List<String>,
    val current: Int = 0,
    val rotate: Int = 0, // minutes between pieces; 0 = never
    val lastSwitch: Long = 0L,
    val bg: String = "card", // "card" or "none"
    val opacity: Int = 85, // card opacity, percent
    val rounded: Boolean = true,
    val quality: String = "balanced",
) {
    fun currentClip(): String? = if (clips.isEmpty()) null else clips[Math.floorMod(current, clips.size)]

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("clips", JSONArray(clips))
        .put("current", current)
        .put("rotate", rotate)
        .put("lastSwitch", lastSwitch)
        .put("bg", bg)
        .put("opacity", opacity)
        .put("rounded", rounded)
        .put("quality", quality)

    companion object {
        fun fromJson(o: JSONObject, id: Int = o.optInt("id")): WidgetConfig {
            val arr = o.optJSONArray("clips") ?: JSONArray()
            val clips = (0 until arr.length()).map { arr.optString(it) }.filter { Store.validId(it) }
            return WidgetConfig(
                id = id,
                clips = clips,
                current = o.optInt("current", 0),
                rotate = o.optInt("rotate", 0).coerceIn(0, 7 * 24 * 60),
                lastSwitch = o.optLong("lastSwitch", 0L),
                bg = if (o.optString("bg") == "none") "none" else "card",
                opacity = o.optInt("opacity", 85).coerceIn(0, 100),
                rounded = o.optBoolean("rounded", true),
                quality = Quality.of(o.optString("quality")).key,
            )
        }
    }
}

object Store {
    private val idRe = Regex("^[a-z0-9_-]{1,64}$")
    private val lock = Any()

    fun validId(s: String?): Boolean = s != null && idRe.matches(s)

    private fun dir(ctx: Context, name: String) = File(ctx.filesDir, name).apply { mkdirs() }

    // ---- widgets ----

    fun placedIds(ctx: Context): IntArray =
        AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, AsciiWidget::class.java))

    fun widget(ctx: Context, id: Int): WidgetConfig? = synchronized(lock) {
        val f = File(dir(ctx, "widgets"), "$id.json")
        if (!f.exists()) return null
        try { WidgetConfig.fromJson(JSONObject(f.readText()), id) } catch (e: Exception) { null }
    }

    fun saveWidget(ctx: Context, cfg: WidgetConfig) = synchronized(lock) {
        val f = File(dir(ctx, "widgets"), "${cfg.id}.json")
        val tmp = File(f.path + ".tmp")
        tmp.writeText(cfg.toJson().toString())
        tmp.renameTo(f)
    }

    fun deleteWidget(ctx: Context, id: Int) = synchronized(lock) {
        File(dir(ctx, "widgets"), "$id.json").delete()
    }

    // ---- pending pins: a config waiting for the home screen to say which id it got ----

    fun putPending(ctx: Context, token: String, cfg: JSONObject) = synchronized(lock) {
        File(dir(ctx, "pending"), "$token.json").writeText(cfg.toString())
    }

    fun takePending(ctx: Context, token: String): JSONObject? = synchronized(lock) {
        if (!validId(token)) return null
        val f = File(dir(ctx, "pending"), "$token.json")
        if (!f.exists()) return null
        val o = try { JSONObject(f.readText()) } catch (e: Exception) { null }
        f.delete()
        o
    }

    // ---- clips ----

    fun newClipId(): String =
        "c" + java.lang.Long.toString(System.currentTimeMillis(), 36) + java.lang.Long.toString((Math.random() * 1e9).toLong(), 36)

    private fun clipDir(ctx: Context, id: String): File {
        require(validId(id)) { "bad clip id" }
        return File(dir(ctx, "clips"), id)
    }

    fun saveClip(ctx: Context, id: String, meta: JSONObject, data: FrameData) {
        val d = clipDir(ctx, id).apply { mkdirs() }
        meta.put("id", id).put("count", data.count).put("cols", data.cols).put("rows", data.rows)
        meta.put("created", System.currentTimeMillis())
        GZIPOutputStream(File(d, "frames.bin.gz").outputStream().buffered()).use { data.write(it) }
        File(d, "meta.json").writeText(meta.toString())
    }

    fun clipMeta(ctx: Context, id: String): JSONObject? {
        if (!validId(id)) return null
        val f = File(clipDir(ctx, id), "meta.json")
        return if (f.exists()) try { JSONObject(f.readText()) } catch (e: Exception) { null } else null
    }

    fun frames(ctx: Context, id: String): FrameData? {
        if (!validId(id)) return null
        val f = File(clipDir(ctx, id), "frames.bin.gz")
        if (!f.exists()) return null
        return GZIPInputStream(f.inputStream().buffered()).use { FrameData.read(it) }
    }

    /** The clip's frames, unzipped, as the page reads them for previews. */
    fun framesStream(ctx: Context, id: String): InputStream? {
        if (!validId(id)) return null
        val f = File(clipDir(ctx, id), "frames.bin.gz")
        return if (f.exists()) GZIPInputStream(f.inputStream().buffered()) else null
    }

    /** Deletes clips no widget or pending pin uses, keeping anything from the last day (drafts). */
    fun gc(ctx: Context) = synchronized(lock) {
        val used = HashSet<String>()
        val placed = placedIds(ctx).toHashSet()
        dir(ctx, "widgets").listFiles()?.forEach { f ->
            val id = f.nameWithoutExtension.toIntOrNull()
            if (id != null && id !in placed && f.lastModified() < System.currentTimeMillis() - 60_000) { f.delete(); return@forEach }
            try { WidgetConfig.fromJson(JSONObject(f.readText())).clips.forEach { used.add(it) } } catch (_: Exception) {}
        }
        dir(ctx, "pending").listFiles()?.forEach { f ->
            if (f.lastModified() < System.currentTimeMillis() - 86_400_000L) { f.delete(); return@forEach }
            try {
                val arr = JSONObject(f.readText()).optJSONArray("clips")
                if (arr != null) for (i in 0 until arr.length()) used.add(arr.optString(i))
            } catch (_: Exception) {}
        }
        val dayAgo = System.currentTimeMillis() - 86_400_000L
        dir(ctx, "clips").listFiles()?.forEach { d ->
            if (d.name !in used && d.lastModified() < dayAgo) d.deleteRecursively()
        }
    }

    fun parseColor(s: String?, fallback: Int): Int {
        if (s == null || s.length != 7 || s[0] != '#') return fallback
        return try { Integer.parseInt(s.substring(1), 16) } catch (e: NumberFormatException) { fallback }
    }
}
