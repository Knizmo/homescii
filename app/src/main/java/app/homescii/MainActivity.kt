package app.homescii

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONObject

/**
 * One WebView showing the app's screens (gallery, piece page, widget editor, GIF import), drawn
 * in the ascii.rest style. The screens are in assets/web; [Bridge] is how they reach the phone.
 */
open class MainActivity : Activity() {
    lateinit var web: WebView
    private lateinit var bridge: Bridge
    var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        private set
    open val configuring: Boolean get() = false

    val mode: String
        get() = when {
            configuring -> "configure"
            widgetId != AppWidgetManager.INVALID_APPWIDGET_ID -> "edit"
            else -> "browse"
        }

    private var pickCols = 120
    private var pickSpeed = 1f

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (configuring) {
            // Until the page says otherwise, backing out removes the half-placed widget.
            setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
            if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        }

        val root = FrameLayout(this)
        root.setBackgroundColor(PAPER)
        web = WebView(this)
        web.setBackgroundColor(PAPER)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        // Keep the page clear of the status bar, navigation bar and keyboard (Android 15 draws edge to edge).
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime() or WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        window.statusBarColor = PAPER
        window.navigationBarColor = PAPER

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            textZoom = 100
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = true
            setSupportZoom(false)
            // Tile previews draw text pieces at a few pixels a character: no minimum, no boosting.
            minimumFontSize = 1
            minimumLogicalFontSize = 1
            layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
        }
        web.isVerticalScrollBarEnabled = false
        bridge = Bridge(this)
        web.addJavascriptInterface(bridge, "HS")
        web.webViewClient = LocalClient(this)
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                Log.d("homescii-web", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
                return true
            }
        }
        val route = when (mode) {
            "configure" -> "#/configure/$widgetId"
            "edit" -> "#/widget/$widgetId"
            else -> "#/"
        }
        web.loadUrl("${LocalClient.ORIGIN}/index.html$route")
        WidgetUpdater.run { Scheduler.reschedule(applicationContext) }
    }

    /** Sends an event to the page: window.HSevent(type, payload). payload is JSON text. */
    fun emit(type: String, payloadJson: String) {
        runOnUiThread {
            if (!isDestroyed && ::web.isInitialized) web.evaluateJavascript("window.HSevent && HSevent(${JSONObject.quote(type)}, $payloadJson)", null)
        }
    }

    fun finishConfigured(id: Int) {
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        finish()
    }

    fun pickImage(cols: Int, speed: Float) {
        pickCols = cols
        pickSpeed = speed
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/gif", "image/png", "image/jpeg", "image/webp"))
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, PICK)
        } catch (e: Exception) {
            emit("import-error", JSONObject.quote("no file picker on this phone"))
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) { emit("import-cancel", "{}"); return }
        bridge.onPicked(uri, pickCols, pickSpeed)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("(window.hsBack ? hsBack() : false)") { r ->
            if (r != "true") backOut()
        }
    }

    private fun backOut() {
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val PICK = 41
        private val PAPER = Color.rgb(0x16, 0x17, 0x1B)
    }
}

/** Opened by the home screen for a widget being placed; same screens, ends by handing the widget back. */
class ConfigureActivity : MainActivity() {
    override val configuring: Boolean get() = true
}
