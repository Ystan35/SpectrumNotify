package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

// Opening a saved material (a file or a link), shared by the Materials screen and Oli (R7, R8).

/** Meeting links open their own app (Teams, Zoom, Meet), never a browser tab. */
fun isAppLink(url: String): Boolean {
    val host = Uri.parse(url).host?.lowercase().orEmpty()
    return listOf("teams.microsoft.com", "teams.live.com", "zoom.us", "meet.google.com", "webex.com").any { host == it || host.endsWith(".$it") }
}

/**
 * A lecturer's link (a recording, a Drive folder, a form, a Spectrum page): an in-app browser tab in the app's colours
 * (R12). It uses the browser's own sign-ins, so Drive, YouTube and Spectrum stay signed in; ✕ comes back to the app,
 * and the menu has Share and "Open in browser". Meeting links and anything that is not a web page open as before.
 */
fun Activity.openLink(url: String) {
    if (url.isEmpty()) return
    val uri = Uri.parse(url)
    if (uri.scheme in setOf("http", "https") && !isAppLink(url)) try {
        val colours = androidx.browser.customtabs.CustomTabColorSchemeParams.Builder().setToolbarColor(Ui.BAR).setNavigationBarColor(Ui.BG).build()
        val toBrowser = android.app.PendingIntent.getActivity(this, url.hashCode(), Intent(Intent.ACTION_VIEW, uri),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        androidx.browser.customtabs.CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colours)
            .setColorScheme(if (Ui.dark) androidx.browser.customtabs.CustomTabsIntent.COLOR_SCHEME_DARK else androidx.browser.customtabs.CustomTabsIntent.COLOR_SCHEME_LIGHT)
            .setShowTitle(true)
            .setShareState(androidx.browser.customtabs.CustomTabsIntent.SHARE_STATE_ON)
            .addMenuItem("Open in browser", toBrowser)
            .build().launchUrl(this, uri)
        return
    } catch (_: Exception) { /* no browser that offers tabs: open it as before */ }
    try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    catch (_: Exception) { Toast.makeText(this, "Cannot open this link", Toast.LENGTH_SHORT).show() }
}

/** What a tap on a saved item does: a link opens, a single file downloads and opens, anything else opens on Spectrum. */
fun Activity.openMaterialItem(m: JSONObject) {
    val fs = (m.optJSONArray("f") ?: org.json.JSONArray()).objs()
    when {
        m.str("mod") == "url" -> openLink(fs.firstOrNull()?.str("u")?.ifEmpty { null } ?: m.str("u"))
        fs.size == 1 && m.str("mod") in setOf("resource", "folder") -> openMaterialFile(fs[0])
        else -> openLink(m.str("u"))
    }
}

/**
 * Downloads a Spectrum file with your login and opens it. A file already downloaded (same size) opens straight
 * away. The login is added only when the file is on your own Spectrum site; anything else opens in the browser.
 */
fun Activity.openMaterialFile(f: JSONObject, where: String = "") {
    val url = f.str("u")
    val p = Prefs(this)
    val siteHost = Uri.parse(p.site).host
    if (url.isEmpty() || p.token.isEmpty() || !Uri.parse(url).host.equals(siteHost, true)) { openLink(url); return }
    val name = f.str("n").ifEmpty { "file" }.replace(Regex("""[^\w.\- ()]"""), "_")
    val dir = File(cacheDir, "materials/" + Integer.toHexString(url.hashCode()))
    val out = File(dir, name)
    val expected = f.optLong("s")
    if (out.exists() && (expected <= 0 || out.length() == expected)) { viewMaterial(out, f.str("m"), where); return }
    Toast.makeText(this, "Downloading $name…", Toast.LENGTH_SHORT).show()
    Thread {
        val ok = try {
            dir.mkdirs()
            val c = URL(url + (if ('?' in url) "&" else "?") + "token=" + Uri.encode(p.token)).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 60000
            // Moodle answers a bad or expired login with a small JSON error, not the file
            if (c.responseCode != 200 || c.contentType?.startsWith("application/json") == true) false
            else {
                val tmp = File(dir, "$name.part")
                c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                tmp.renameTo(out)
            }
        } catch (_: Exception) { false }
        runOnUiThread {
            if (ok) viewMaterial(out, f.str("m"), where)
            else Toast.makeText(this, "Couldn't download $name. Check your internet, or log in again in Settings.", Toast.LENGTH_LONG).show()
        }
    }.start()
}

/** PDF and Office files open in the app's own viewer (R10); anything else in the phone's matching app. */
fun Activity.viewMaterial(file: File, mime: String, where: String = "") {
    if (ViewerActivity.reads(file)) { ViewerActivity.open(this, file, mime, where); return }
    val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", file)
    try {
        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime.ifEmpty { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (_: Exception) {
        Toast.makeText(this, "No app on this phone opens ${file.extension.uppercase()} files.", Toast.LENGTH_LONG).show()
    }
}
