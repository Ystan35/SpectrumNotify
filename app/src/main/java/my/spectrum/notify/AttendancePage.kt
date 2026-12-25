package my.spectrum.notify

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.ConsoleMessage
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout

/** The way in for callers: a Spectrum page inside the app, where you mark attendance by hand. Only ever from a tap. */
object AttendancePage {
    internal const val EXTRA_URL = "url"
    private val MICROSOFT = setOf("login.microsoftonline.com", "login.microsoft.com", "login.live.com")

    /** Null when [url] is not an https page of your own Spectrum: open that in the browser instead. */
    fun intent(ctx: Context, url: String): Intent? =
        if (!allowed(ctx, url)) null
        // the address travels as an extra: Android logs an intent's data
        else Intent(ctx, AttendancePageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_URL, url)

    internal fun allowed(ctx: Context, url: String): Boolean = onSite(Uri.parse(url), Prefs(ctx).site)

    // the whole authority has to match: user info, another port, a look-alike host and backslash tricks all differ
    internal fun onSite(u: Uri, site: String): Boolean =
        u.scheme == "https" && u.encodedAuthority.equals(Uri.parse(site).encodedAuthority, ignoreCase = true)

    /** Spectrum and the sign-in stay in the page: Microsoft, and wherever a sign-in page on the way leads. */
    internal fun staysInPage(from: Uri, to: Uri, site: String): Boolean {
        if (to.scheme != "https") return false
        if (onSite(to, site) || to.host in MICROSOFT) return true
        return !onSite(from, site) || signInPath(from)
    }

    internal fun signInPath(u: Uri): Boolean = u.path.orEmpty().let { "/login/" in it || "/auth/" in it }
}

/**
 * One Spectrum page, sharing the cookies of the in-app sign-in. The app only shows it: nothing is put into it or read
 * from it, and neither its address nor its content is logged or saved.
 */
class AttendancePageActivity : BaseActivity() {
    private lateinit var web: WebView
    private lateinit var failed: LinearLayout
    private lateinit var page: String
    /** The one extra load after a sign-in has been used. */
    private var returned = false
    /** A page of Spectrum's own has finished since the last sign-in page. */
    private var arrived = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = intent.getStringExtra(AttendancePage.EXTRA_URL).orEmpty()
        if (!AttendancePage.allowed(this, page)) { finish(); return }
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        Ui.setup(this)
        val site = Prefs(this).site

        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BAR
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        val top = webTopBar("Spectrum attendance")
        top.addView(button("Open in browser", Emphasis.SECONDARY) { openUrl(page) })
        root.addView(top)

        web = WebView(this)
        failed = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            visibility = View.GONE
        }
        failed.label("This page did not load. Check your connection.", Type.BODY, Ui.TEXT, 0)
        failed.btn("Try again", Emphasis.PRIMARY) { show(true); web.loadUrl(page) }
        failed.btn("Open in browser") { openUrl(page) }
        root.addView(failed)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        web.forSignIn()
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.isSaveEnabled = false   // nothing half typed is saved
        web.settings.setSupportMultipleWindows(true)
        web.setDownloadListener { url, _, _, _, _ -> leave(url) }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                if (AttendancePage.staysInPage(Uri.parse(view.url ?: page), request.url, site)) return false
                leave(request.url.toString())
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = show(true)

            override fun onPageFinished(view: WebView, url: String) {
                if (failed.visibility == View.VISIBLE) return
                val u = Uri.parse(url)
                if (!AttendancePage.onSite(u, site) || AttendancePage.signInPath(u)) { arrived = false; return }
                if (arrived) return
                // Spectrum forgets where you were going while you sign in: ask for the page once more, never in a loop
                if (!returned && url != page && isDashboard(url, site)) {
                    returned = true
                    view.loadUrl(page)
                } else {
                    arrived = true
                    view.clearHistory()   // back leaves, not back into the sign-in
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
                if (request.isForMainFrame) show(false)
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (error.url == view.url) show(false)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            // the default writes the page's messages and address to the phone's log
            override fun onConsoleMessage(message: ConsoleMessage) = true

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (!isUserGesture) return false
                // a throwaway view only learns where the new window was going
                val popup = WebView(view.context)
                popup.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                        leave(request.url.toString())
                        v.post { v.destroy() }
                        return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }
        // your tap opened this. Android bringing it back is no tap, and opening attendance can sign you present
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) web.loadUrl(page)
        else {
            web.visibility = View.GONE
            val held = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(12))
            }
            held.label("Spectrum attendance page, not loaded. Opening it can sign you present.", Type.BODY, Ui.TEXT, 0)
            held.btn("Load page", Emphasis.PRIMARY) { root.removeView(held); show(true); web.loadUrl(page) }
            root.addView(held, 1)
        }
    }

    private fun show(loaded: Boolean) {
        web.visibility = if (loaded) View.VISIBLE else View.GONE
        failed.visibility = if (loaded) View.GONE else View.VISIBLE
    }

    /** Web, mail and phone links only: "spectrumnotify://" and "app:" links would change the login or settings. */
    private fun leave(url: String) {
        if (Uri.parse(url).scheme in setOf("https", "http", "mailto", "tel")) openUrl(url)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else finish()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}
