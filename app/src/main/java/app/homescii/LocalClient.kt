package app.homescii

import android.content.Intent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * The app's pages live at https://homescii.local/, served from the app itself: its screens from
 * assets, pieces through [Library], saved clips from storage. Anything else opens in the browser.
 */
class LocalClient(private val act: MainActivity) : WebViewClient() {
    companion object {
        const val HOST = "homescii.local"
        const val ORIGIN = "https://$HOST"
    }

    private val clipRe = Regex("^/clip/([a-z0-9_-]{1,64})/(meta\\.json|frames\\.bin)$")
    private val pieceRe = Regex("^/piece/([a-z0-9][a-z0-9-]{0,63})\\.js$")

    override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
        val url = req.url
        if (url.host != HOST) return null
        return try {
            serve(url.path ?: "/")
        } catch (e: Exception) {
            respond(500, "text/plain", ByteArrayInputStream((e.message ?: "error").toByteArray()))
        }
    }

    override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
        if (req.url.host == HOST) return false
        try { act.startActivity(Intent(Intent.ACTION_VIEW, req.url)) } catch (_: Exception) {}
        return true
    }

    private fun serve(path: String): WebResourceResponse {
        val ctx = act.applicationContext
        if (path.contains("..")) return notFound()
        when {
            path == "/" || path == "/index.html" -> return asset("web/index.html")
            path.startsWith("/web/") -> return asset("web/" + path.removePrefix("/web/"))
            path.startsWith("/lib/") -> return asset("lib/" + path.removePrefix("/lib/"))
            path.startsWith("/fonts/") -> return asset("fonts/" + path.removePrefix("/fonts/"))
            path == "/catalog.json" -> return respond(200, "application/json", ByteArrayInputStream(Library.catalog(ctx)))
        }
        pieceRe.find(path)?.let { m ->
            val src = Library.piece(ctx, m.groupValues[1]) ?: return notFound()
            return respond(200, "text/javascript", ByteArrayInputStream(src))
        }
        clipRe.find(path)?.let { m ->
            val id = m.groupValues[1]
            return if (m.groupValues[2] == "meta.json") {
                val meta = Store.clipMeta(ctx, id) ?: return notFound()
                respond(200, "application/json", ByteArrayInputStream(meta.toString().toByteArray()))
            } else {
                val s = Store.framesStream(ctx, id) ?: return notFound()
                respond(200, "application/octet-stream", s)
            }
        }
        return notFound()
    }

    private fun asset(path: String): WebResourceResponse = try {
        respond(200, mime(path), act.assets.open(path))
    } catch (e: Exception) {
        notFound()
    }

    private fun mime(path: String) = when (path.substringAfterLast('.', "")) {
        "html" -> "text/html"
        "js", "mjs" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "ttf" -> "font/ttf"
        "woff2" -> "font/woff2"
        "png" -> "image/png"
        "svg" -> "image/svg+xml"
        "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    private fun notFound() = respond(404, "text/plain", ByteArrayInputStream("not found".toByteArray()))

    private fun respond(code: Int, mime: String, body: InputStream): WebResourceResponse {
        val reason = when (code) { 200 -> "OK"; 404 -> "Not Found"; else -> "Error" }
        val text = mime.startsWith("text/") || mime == "application/json"
        return WebResourceResponse(
            mime, if (text) "utf-8" else null, code, reason,
            mapOf("Cache-Control" to "no-cache", "Access-Control-Allow-Origin" to "*"),
            body,
        )
    }
}
