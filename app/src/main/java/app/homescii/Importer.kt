package app.homescii

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/** Your own GIF or picture → a clip of coloured dots, saved like any other piece. */
object Importer {
    private const val MAX_BYTES = 60 * 1024 * 1024

    fun import(ctx: Context, uri: Uri, cols: Int, speed: Float, progress: (Float) -> Unit): JSONObject {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) throw IllegalArgumentException("that file is over 60 MB")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: throw IllegalArgumentException("couldn't open that file")

        val converted = if (GifClip.isGif(bytes)) {
            GifClip.fromGif(bytes, cols, speed, progress)
        } else {
            // A still picture: decode at a sensible size and convert one frame.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0) throw IllegalArgumentException("that isn't a picture this app can read")
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1000) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IllegalArgumentException("couldn't decode that picture")
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val c = GifClip.fromPixels(bmp.width, bmp.height, px, cols)
            bmp.recycle()
            progress(1f)
            c
        }

        val name = displayName(ctx, uri)
        val pal = JSONArray()
        converted.palette.forEach { pal.put(hex(it)) }
        val meta = JSONObject()
            .put("piece", "")
            .put("name", name)
            .put("category", "my art")
            .put("note", if (converted.data.count > 1) "your gif, in coloured dots" else "your picture, in coloured dots")
            .put("cell", 1)
            .put("fps", converted.fps.toDouble())
            .put("exact", converted.exact)
            .put("palette", pal)
            .put("ground", hex(ImageToCells.GROUND))
            .put("options", JSONObject())
            .put("speed", speed.toDouble())
            .put("source", "image")
        val id = Store.newClipId()
        Store.saveClip(ctx, id, meta, converted.data)
        return meta
    }

    private fun hex(c: Int): String = "#" + Integer.toHexString((c and 0xFFFFFF) or 0x1000000).substring(1)

    private fun displayName(ctx: Context, uri: Uri): String {
        var name = "my gif"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        } catch (_: Exception) {}
        return name.substringBeforeLast('.').lowercase().take(40).ifBlank { "my gif" }
    }
}
