package my.spectrum.notify

import android.app.Application

/**
 * Saves any uncaught crash to files/crash.txt (last 200 lines) before the system handles it.
 * The file survives the restart, so a crash-on-launch loop can still be diagnosed:
 * the next successful launch reads and logs it, then clears it.
 */
class App : Application() {
    /** The phone switched light and dark, or changed its text size: the widgets follow while the app is alive. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        try { AppWidgets.updateAll(this) } catch (_: Exception) { }
    }

    override fun onCreate() {
        super.onCreate()
        // the UM course list (2 000+ courses) is parsed once per process; doing it on first use froze Home (ANR)
        Thread { try { Catalog.load(this) } catch (_: Exception) { } }.start()
        // the encrypted store (login token) takes a while to unlock: open it now, off the main thread, so Home does not wait
        Thread { try { Prefs(this).token } catch (_: Exception) { } }.start()
        try {
            val p = Prefs(this)
            val code = packageManager.getPackageInfo(packageName, 0).let {
                if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else it.versionCode
            }
            keepLightOnUpdate(this, p.buildVersionCode, code)
            val before = p.buildVersionCode
            if (before != code) {
                // nothing stored from before (the data was cleared): start as a new install, with the tour
                if (before == 0) getSharedPreferences(Guide.FRESH, MODE_PRIVATE).edit().putBoolean("fresh", true).apply()
                p.buildVersionCode = code
                p.updateSeenCode = 0   // new install/update: allow one update notification for newer versions
                WhatsNew.onVersionChange(this, code, freshInstall = before == 0)
                p.dropOldAttendanceLabels()
            }
        } catch (_: Exception) { }
        // a saved change redraws the home-screen widgets; off the main thread, as it opens the saved files
        Thread { try { AppWidgets.watch(this) } catch (_: Exception) { } }.start()
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val text = android.util.Log.getStackTraceString(e)
                java.io.File(filesDir, "crash.txt")
                    .writeText("${System.currentTimeMillis()} thread=${t.name}\n$text")
            } catch (_: Exception) { }
            default?.uncaughtException(t, e)
        }
        // if a previous crash was captured, surface it once, then CLEAR the file —
        // otherwise the same old crash re-logs with a fresh "just now" label every launch
        try {
            val f = java.io.File(filesDir, "crash.txt")
            if (f.exists()) {
                val ts = f.useLines { it.firstOrNull() }?.substringBefore(" ")?.toLongOrNull()
                val ageDays = ts?.let { (System.currentTimeMillis() - it) / 86_400_000L }
                val ageNote = if (ageDays != null && ageDays >= 1) " (from $ageDays day(s) ago — already fixed)" else ""
                NotifyLog.sys(this, "Last crash$ageNote: " + f.readText().take(300))
                f.delete()
            }
        } catch (_: Exception) { }
    }
}

/**
 * New installs follow the phone's light / dark (Colour mode "Phone"); before 0.39.1 the unset default was Light, so an
 * update from an older version that never chose keeps Light. [previousCode] 0 = a fresh install.
 */
internal fun keepLightOnUpdate(ctx: android.content.Context, previousCode: Int, code: Int) {
    val sp = ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    // only an update from before 106 (0.39.1): from 106 on, an unset mode already meant "Phone"
    if (previousCode in 1 until 106 && code >= previousCode && !sp.contains("themeMode")) sp.edit().putInt("themeMode", 1).apply()
}
