package fr.lnkhey.ytubelink

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

/** The app screen: the local web interface shown in a WebView. */
class MainActivity : Activity() {
    companion object {
        /**
         * Intent extra: where to open the app. "player" (notification, lock
         * screen), "remote", "search" or "party" (shortcuts of the app icon).
         */
        const val EXTRA_OPEN = "fr.lnkhey.ytubelink.OPEN"
        private val PLACES = setOf("player", "remote", "search", "party")

        fun place(intent: Intent?): String? = intent?.getStringExtra(EXTRA_OPEN)?.takeIf { it in PLACES }
    }

    private lateinit var web: WebView
    private val url = "http://127.0.0.1:${Core.PORT}/"

    /** Android 13+: "back" handler, registered only while the page has something to close. */
    private var backCallback: Any? = null

    /** Opened from the notification or a shortcut: the page goes there as soon as it starts. */
    @Volatile private var openAt: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openAt = place(intent)
        Core.init(this)
        Core.ensureLounge()
        PlaybackService.start(this)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)

        val root = FrameLayout(this)
        root.setBackgroundColor(0xFF0F0F13.toInt())
        web = WebView(this)
        web.setBackgroundColor(0xFF0F0F13.toInt())
        // No Android "stretch" at the end of a scroll: it stretched the whole
        // page, header and tab bar included.
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "YTLNative")
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                // The local server starts in parallel: try again.
                if (request.isForMainFrame) view.postDelayed({ view.loadUrl(url) }, 500)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url
                if (target.host == "127.0.0.1") return false
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, target))
                } catch (e: Exception) {
                    // no app to open this link
                }
                return true
            }
        }
        // Without this client, the WebView doesn't show the JS alert() and confirm():
        // confirm() would answer "no" without showing anything.
        web.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(message)
                    .setPositiveButton(I18n.t("ok")) { _, _ -> result.confirm() }
                    .setOnCancelListener { result.confirm() }
                    .show()
                return true
            }

            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(message)
                    .setPositiveButton(I18n.t("yes")) { _, _ -> result.confirm() }
                    .setNegativeButton(I18n.t("cancel")) { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }
        }
        root.addView(
            web,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
                )
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                // Insets already applied here: the WebView must not get them,
                // otherwise the page adds them a 2nd time (gap at the top and under the tabs).
                WindowInsets.CONSUMED
            } else {
                v.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
                insets.consumeSystemWindowInsets()
            }
        }
        setContentView(root)
        web.loadUrl(url)
    }

    // App already open, brought back by the notification or a shortcut.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val at = place(intent) ?: return
        if (::web.isInitialized) web.evaluateJavascript("window.ytlOpen && window.ytlOpen('$at')", null)
    }

    override fun onResume() {
        super.onResume()
        Core.ensureLounge()
        if (::web.isInitialized) web.evaluateJavascript("window.ytlResume && window.ytlResume()", null)
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    // "Back" is handled by the interface (window, then player, then back to the
    // Queue tab); on the Queue tab, the app goes to the background, as usual.
    // Android 13+ (enableOnBackInvokedCallback): see setBackHandled; this
    // method is then only used by older versions.
    @Deprecated("Still called here: the app doesn't enable enableOnBackInvokedCallback")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!::web.isInitialized) {
            super.onBackPressed()
            return
        }
        web.evaluateJavascript("window.ytlBack ? window.ytlBack() : false") { closed ->
            if (closed != "true") moveTaskToBack(true)
        }
    }

    @SuppressLint("NewApi")
    private fun applyBackHandled(on: Boolean) {
        if (Build.VERSION.SDK_INT < 33) return
        val dispatcher = onBackInvokedDispatcher
        val current = backCallback as OnBackInvokedCallback?
        if (on && current == null) {
            val cb = OnBackInvokedCallback {
                web.evaluateJavascript("window.ytlBack ? window.ytlBack() : false") { closed ->
                    if (closed != "true") moveTaskToBack(true)
                }
            }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
            backCallback = cb
        } else if (!on && current != null) {
            dispatcher.unregisterOnBackInvokedCallback(current)
            backCallback = null
        }
    }

    // The phone's volume buttons control the TV while the app is open.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if ((code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) && Core.hasTv()) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                Core.volumeStep(if (code == KeyEvent.KEYCODE_VOLUME_UP) 5 else -5)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** Small native functions available to the web interface. */
    inner class Bridge {
        @JavascriptInterface
        fun isBatteryExempt(): Boolean {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            return pm.isIgnoringBatteryOptimizations(packageName)
        }

        @JavascriptInterface
        fun requestBatteryExempt() {
            runOnUiThread {
                try {
                    startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
                    )
                } catch (e: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (e2: Exception) {
                        // setting unavailable
                    }
                }
            }
        }

        /** Opens Android's Share menu (WhatsApp, SMS…) with this text. */
        @JavascriptInterface
        fun share(text: String) {
            runOnUiThread {
                try {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    startActivity(Intent.createChooser(send, I18n.t("invite_to_party")))
                } catch (e: Exception) {
                    // no sharing app
                }
            }
        }

        /**
         * "Install" button of a new version: "permission" (Android must first
         * allow YTubeLink to install apps: its settings page opens), "started"
         * (download, then Android asks to confirm) or "browser" (no .apk link).
         */
        @JavascriptInterface
        fun installUpdate(): String {
            val release = Updates.available ?: return ""
            if (!release.url.endsWith(".apk")) {
                openUrl(release.url)
                return "browser"
            }
            if (!packageManager.canRequestPackageInstalls()) {
                runOnUiThread {
                    try {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")),
                        )
                    } catch (e: Exception) {
                        openUrl(release.url)
                    }
                }
                return "permission"
            }
            Updates.install(applicationContext, Core.http)
            return "started"
        }

        /** Opens a link of the project's releases (download of a new version). */
        @JavascriptInterface
        fun openUrl(url: String) {
            if (!url.startsWith(Updates.RELEASES)) return
            runOnUiThread {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) {
                    // no browser
                }
            }
        }

        /**
         * Android 13+: the page says whether "back" has something to close. If
         * not, no handler: the system takes "back" and shows its predictive
         * "back to home" animation.
         */
        @JavascriptInterface
        fun setBackHandled(on: Boolean) {
            if (Build.VERSION.SDK_INT < 33) return
            runOnUiThread { applyBackHandled(on) }
        }

        /** Where the app was opened ("player", "remote"...), once (then forgotten); "" otherwise. */
        @JavascriptInterface
        fun takeOpen(): String {
            val v = openAt ?: ""
            openAt = null
            return v
        }

        @JavascriptInterface
        fun appVersion(): String = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }
}
