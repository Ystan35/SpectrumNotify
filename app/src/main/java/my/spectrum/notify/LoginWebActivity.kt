package my.spectrum.notify

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.http.SslError
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast

/**
 * In-app Spectrum sign-in. Spectrum forgets the pending token request while you sign in through
 * Microsoft, so after sign-in lands on the dashboard this page asks for the token again, now that
 * a session exists, and catches the spectrumnotify:// redirect itself.
 */
class LoginWebActivity : BaseActivity() {
    private lateinit var p: Prefs
    private lateinit var web: WebView
    private lateinit var launchUrl: String
    private var retries = 0
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.setup(this)
        p = Prefs(this)
        launchUrl = Login.launchUrl(p)

        window.statusBarColor = Ui.BG
        window.navigationBarColor = Ui.BAR
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        root.addView(webTopBar("Sign in to Spectrum"))

        web = WebView(this)
        val loading = ProgressBar(this).apply {
            indeterminateTintList = ColorStateList.valueOf(Ui.CYAN)
            contentDescription = "Loading"
        }
        root.addView(loading, LinearLayout.LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val failed = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            visibility = View.GONE
        }
        fun show(ok: Boolean) {
            web.visibility = if (ok) View.VISIBLE else View.GONE
            failed.visibility = if (ok) View.GONE else View.VISIBLE
            loading.visibility = if (ok) View.VISIBLE else View.GONE
        }
        failed.label("This page did not load. Check your connection.", Type.BODY, Ui.TEXT, 0)
        failed.btn("Try again", Emphasis.PRIMARY) {
            retries = 0
            launchUrl = Login.launchUrl(p)   // a fresh attempt, as when this screen opens
            show(true)
            web.loadUrl(launchUrl)
        }
        root.addView(failed)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        web.forSignIn()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("spectrumnotify://")) {
                    gotToken(url)
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = show(true)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError?) {
                if (!done && request.isForMainFrame && request.url.scheme != "spectrumnotify") show(false)
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                if (!done && error.url == view.url) show(false)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (done) return   // the blank page while the token is checked keeps the loading sign
                loading.visibility = View.GONE
                if (failed.visibility == View.VISIBLE || retries >= 2) return
                if (isDashboard(url, p.site)) {
                    retries++
                    view.loadUrl(launchUrl)  // signed in now: ask for the token again
                }
            }
        }
        web.loadUrl(launchUrl)
    }

    private fun gotToken(url: String) {
        if (done) return
        done = true
        web.loadUrl("about:blank")
        val parsed = Login.parseRedirect(p, url)
        val tok = parsed.first
        if (tok == null) {
            NotifyLog.sys(this, parsed.second ?: "Login failed")
            Toast.makeText(this, parsed.second ?: "Login failed", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        Login.saveAndVerify(this, tok) { msg ->
            runOnUiThread {
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else finish()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}

/** The bar over an in-app web page: back arrow, then [title]. */
internal fun Activity.webTopBar(title: String): LinearLayout {
    val top = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Ui.BAR)
        setPadding(dp(8), dp(8), dp(16), dp(8))
    }
    top.addView(TextView(this).apply {
        text = "←"
        contentDescription = "Back"
        textSize = Type.HEADLINE * Ui.fontScale
        setTextColor(Ui.TEXT)
        setPadding(dp(12), dp(8), dp(16), dp(8))
        setOnClickListener { finish() }
    })
    top.addView(TextView(this).apply {
        text = title
        textSize = Type.TITLE * Ui.fontScale
        setTextColor(Ui.TEXT)
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    return top
}

/** What the Microsoft sign-in needs; the app's web pages share these cookies, and Log out removes them. */
internal fun WebView.forSignIn() {
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    CookieManager.getInstance().setAcceptCookie(true)
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
}

/** Where Spectrum drops you after the Microsoft sign-in, having forgotten where you were going. */
internal fun isDashboard(url: String, site: String): Boolean {
    val u = Uri.parse(url)
    if (u.host != Uri.parse(site).host) return false
    val path = u.path ?: ""
    return path == "/" || path.startsWith("/my") || path.startsWith("/course") || path.startsWith("/index")
}
