package app.homescii

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Where pieces come from: live from ascii.rest (cached on the phone), else the copy built into
 * the app. A piece used on a widget is kept for good, so its options can be edited offline.
 */
object Library {
    private const val BASE = "https://ascii.rest"
    private const val TAG = "homescii"
    private val nameRe = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
    private val pieceInPath = Regex("pieces/([a-z0-9][a-z0-9-]*)\\.(?:ts|tsx|js)$")
    private const val FRESH_MS = 3L * 24 * 3600 * 1000

    fun validName(n: String?) = n != null && nameRe.matches(n)

    private fun fetch(url: String, timeoutMs: Int = 8000): ByteArray? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.setRequestProperty("User-Agent", "homescii/1.0 (Android)")
        try {
            if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null
        } finally {
            c.disconnect()
        }
    } catch (e: Exception) {
        Log.i(TAG, "offline? $url: ${e.message}")
        offlineUntil = System.currentTimeMillis() + 60_000
        null
    }

    private fun asset(ctx: Context, path: String): ByteArray? = try {
        ctx.assets.open(path).use { it.readBytes() }
    } catch (e: FileNotFoundException) {
        null
    } catch (e: Exception) {
        null
    }

    private fun looksLikePiece(b: ByteArray): Boolean {
        val head = String(b, 0, minOf(b.size, 4000), Charsets.UTF_8)
        return head.contains("export const meta") || head.contains("export { meta")
    }

    /** After a failed connection, skip the network for a minute so offline browsing stays quick. */
    @Volatile private var offlineUntil = 0L

    /**
     * The module source of one piece: kept, then freshly cached, then built in; only pieces the
     * app doesn't have yet (new on ascii.rest) are fetched.
     */
    fun piece(ctx: Context, name: String): ByteArray? {
        if (!validName(name)) return null
        val kept = File(ctx.filesDir, "pieces/$name.js")
        if (kept.exists()) return kept.readBytes()
        val cached = File(ctx.cacheDir, "net/pieces/$name.js")
        if (cached.exists() && System.currentTimeMillis() - cached.lastModified() < FRESH_MS) return cached.readBytes()
        asset(ctx, "lib/pieces/$name.js")?.let { return it }
        if (System.currentTimeMillis() > offlineUntil) {
            val live = fetch("$BASE/pieces/$name.js")
            if (live != null && looksLikePiece(live)) {
                cached.parentFile?.mkdirs()
                cached.writeBytes(live)
                return live
            }
        }
        return if (cached.exists()) cached.readBytes() else null
    }

    /** Keeps a piece on the phone for good (called when it goes on a widget). */
    fun keep(ctx: Context, name: String) {
        if (!validName(name)) return
        val kept = File(ctx.filesDir, "pieces/$name.js")
        if (kept.exists()) return
        val src = piece(ctx, name) ?: return
        kept.parentFile?.mkdirs()
        kept.writeBytes(src)
    }

    /**
     * Every piece name: from the live ascii.rest registry when reachable (so new pieces show up),
     * the last one fetched when not, and always the built-in ones.
     */
    fun catalog(ctx: Context): ByteArray {
        val cache = File(ctx.cacheDir, "net/registry.json")
        val live = fetch("$BASE/r/registry.json", 7000)?.takeIf { it.size > 100 }
        if (live != null) {
            cache.parentFile?.mkdirs()
            cache.writeBytes(live)
        }
        val reg = live ?: (if (cache.exists()) cache.readBytes() else null)
        val names = LinkedHashSet<String>()
        if (reg != null) {
            try {
                val items = JSONObject(String(reg, Charsets.UTF_8)).optJSONArray("items") ?: JSONArray()
                for (i in 0 until items.length()) {
                    val files = items.optJSONObject(i)?.optJSONArray("files") ?: continue
                    for (j in 0 until files.length()) {
                        val p = files.optJSONObject(j)?.optString("path") ?: continue
                        pieceInPath.find(p)?.let { m -> if (validName(m.groupValues[1])) names.add(m.groupValues[1]) }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "registry unreadable", e)
            }
        }
        val bundled = ctx.assets.list("lib/pieces")?.map { it.removeSuffix(".js") } ?: emptyList()
        names.addAll(bundled)
        return JSONObject()
            .put("live", live != null)
            .put("names", JSONArray(names.toList()))
            .toString().toByteArray()
    }
}
