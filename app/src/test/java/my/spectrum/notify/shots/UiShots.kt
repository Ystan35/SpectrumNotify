package my.spectrum.notify

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import my.spectrum.notify.shots.TestSecureStorage

/**
 * UI review screenshots, local only: runs when -PuiShots is given (see app/build.gradle.kts), never in CI.
 * One test per review stage; each writes PNGs and <stage>.json (measured findings) into -PshotDir.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi",
    shadows = [TestSecureStorage.ShadowMasterKeyBuilder::class, TestSecureStorage.ShadowEncryptedSharedPreferences::class],
    instrumentedPackages = ["androidx.security.crypto"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiShots {
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Before fun setUp() {
        assumeTrue("UI shots run only with -PuiShots", System.getProperty("uiShots") != null)
        androidx.work.WorkManager.initialize(ctx, androidx.work.Configuration.Builder().setExecutor { it.run() }.build())
        Shots.seed(ctx)
    }

    private fun <T : Activity> open(cls: Class<T>, v: Shots.Variation, intent: Intent? = null): T {
        Shots.apply(ctx, v)
        val c = if (intent != null) Robolectric.buildActivity(cls, intent) else Robolectric.buildActivity(cls)
        val a = c.setup().get()
        Shots.idle()
        return a
    }

    /** Opens every collapsed section (Settings accordions): a tappable header followed by a hidden body. */
    private fun expandAll(root: View) {
        repeat(3) {
            val heads = Shots.all(root) { v ->
                val p = v.parent as? ViewGroup ?: return@all false
                val i = p.indexOfChild(v)
                v is LinearLayout && v.hasOnClickListeners() && i >= 0 && i + 1 < p.childCount && p.getChildAt(i + 1).visibility == View.GONE &&
                    p.getChildAt(i + 1) is LinearLayout
            }
            heads.forEach { it.performClick() }
            Shots.idle()
        }
    }

    @Test fun stage1MainTabs() {
        val out = ArrayList<Shots.Finding>()
        val log = StringBuilder()
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: Throwable) { log.append("$name: ${e.javaClass.simpleName}: ${e.message}\n${e.stackTrace.take(8).joinToString("\n")}\n\n") }
        }
        for (v in Shots.ALL) {
            step("home ${v.id}") { out += Shots.capture(open(MainActivity::class.java, v), "1-home", v) }
            step("courses ${v.id}") { out += Shots.capture(open(CoursesActivity::class.java, v), "1-courses", v) }
            step("course page ${v.id}") {
                out += Shots.capture(open(CoursesActivity::class.java, v, Intent(ctx, CoursesActivity::class.java).putExtra(CoursesActivity.EXTRA_CODE, "WIA2001")), "1-course-page", v)
            }
            step("timetable ${v.id}") {
                val a = open(TimetableActivity::class.java, v)
                out += Shots.capture(a, "1-timetable-day", v)
                if (Shots.clickText(a.window.decorView, "Week")) out += Shots.capture(a, "1-timetable-week", v) else log.append("timetable: no Week tab\n")
                if (Shots.clickText(a.window.decorView, "Month")) out += Shots.capture(a, "1-timetable-month", v) else log.append("timetable: no Month tab\n")
            }
            step("notifications ${v.id}") { out += Shots.capture(open(NotificationsActivity::class.java, v), "1-notifications", v) }
            step("settings ${v.id}") {
                val a = open(SettingsActivity::class.java, v)
                out += Shots.capture(a, "1-settings", v, full = false)
                expandAll(a.window.decorView)
                out += Shots.capture(a, "1-settings-open", v)
            }
        }
        Shots.write(out, "stage1.json")
        java.io.File(Shots.outDir, "stage1-errors.txt").writeText(log.toString())
    }

    private fun latest(): android.app.Dialog? = org.robolectric.shadows.ShadowDialog.getLatestDialog()

    /** Taps the nearest tappable ancestor of the view showing exactly [text]. */
    private fun tapText(root: View, text: String): Boolean {
        var t: View? = Shots.find(root) { it is android.widget.TextView && it.isShown && it.text?.toString() == text } ?: return false
        while (t != null && !t.hasOnClickListeners()) t = t.parent as? View
        t?.performClick(); Shots.idle()
        return t != null
    }

    private fun call(obj: Any, name: String, vararg args: Any?) {
        val m = obj.javaClass.declaredMethods.first { it.name == name && it.parameterCount == args.size }
        m.isAccessible = true
        m.invoke(obj, *args)
        Shots.idle()
    }

    @Test fun stage2SheetsAndDialogs() {
        val out = ArrayList<Shots.Finding>()
        val log = StringBuilder()
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: Throwable) {
                val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                log.append("$name: ${c.javaClass.simpleName}: ${c.message}\n${c.stackTrace.take(8).joinToString("\n")}\n\n")
            }
        }
        /** Runs [action] on [a], then captures the dialog it opened (and closes it). */
        fun dialog(a: Activity, name: String, v: Shots.Variation, action: () -> Unit): android.app.Dialog? {
            val before = latest()
            action(); Shots.idle()
            val d = latest()
            if (d == null || d === before || !d.isShowing) { log.append("$name ${v.id}: no dialog opened\n"); return null }
            out += Shots.captureDialog(a, d, name, v)
            return d
        }
        val dueTs = java.time.Instant.now().epochSecond + 2 * 86400
        for (v in Shots.ALL) {
            step("due sheet ${v.id}") {
                val a = open(MainActivity::class.java, v)
                dialog(a, "2-due-sheet", v) {
                    a.showDueSheet(Checker.DueItem("Assignment 2: ER diagram for the library system", "WIA2001", dueTs,
                        "https://spectrum.um.edu.my/mod/assign/view.php?id=7002", 7002)) {}
                }?.dismiss()
            }
            step("what's new ${v.id}") {
                val a = open(MainActivity::class.java, v)
                dialog(a, "2-whats-new", v) { a.showWhatsNew(WhatsNew.recent(ctx)) }?.dismiss()
            }
            step("confirm occ ${v.id}") {
                // Home opens it by itself while a course has no Occ (GIG1003 here)
                val a = open(MainActivity::class.java, v)
                val d = latest()
                if (d != null && d.isShowing) { out += Shots.captureDialog(a, d, "2-confirm-occ", v); d.dismiss() }
                else dialog(a, "2-confirm-occ", v) { a.confirmOccDialog(manual = true) }?.dismiss()
            }
            step("undo bar ${v.id}") {
                val a = open(MainActivity::class.java, v)
                a.undoBar("Deadline hidden") {}
                out += Shots.capture(a, "2-undo-bar", v, full = false)
            }
            step("toolbox ${v.id}") {
                val a = open(MainActivity::class.java, v)
                a.window.decorView.findViewWithTag<View>("toolboxBtn").performClick(); Shots.idle()
                out += Shots.capture(a, "2-toolbox", v, full = false)
            }
            step("class popup ${v.id}") {
                // Week and Month open the detail popup (a Day card opens Edit class directly)
                val a = open(TimetableActivity::class.java, v)
                Shots.clickText(a.window.decorView, "Week")
                val d = dialog(a, "2-class-popup", v) {
                    var t: View? = Shots.find(a.window.decorView) { it is android.widget.TextView && it.isShown && it.text.toString().startsWith("WIA2001") }
                    while (t != null && !t.hasOnClickListeners()) t = t.parent as? View
                    t?.performClick()
                }
                if (d != null) {
                    tapText(d.window!!.decorView, "Edit class")
                    val next = org.robolectric.Shadows.shadowOf(a).nextStartedActivity
                    if (next != null) out += Shots.capture(open(TimetableEditActivity::class.java, v, next), "2-edit-class", v)
                    else log.append("edit class ${v.id}: nothing started\n")
                    d.dismiss()
                }
            }
            step("add choice ${v.id}") {
                val a = open(TimetableActivity::class.java, v)
                dialog(a, "2-add-choice", v) { call(a, "showAddChoice") }?.dismiss()
            }
            step("event editor new ${v.id}") {
                val a = open(TimetableActivity::class.java, v)
                dialog(a, "2-event-new", v) { EventsUi.editor(a, null, {}) }?.dismiss()
            }
            step("event editor edit ${v.id}") {
                val a = open(TimetableActivity::class.java, v)
                val e = Events.all(ctx).first { it.title == "Badminton" }
                dialog(a, "2-event-edit", v) { EventsUi.editor(a, e, {}) }?.dismiss()
            }
            step("meeting link ${v.id}") {
                val a = open(CoursesActivity::class.java, v)
                dialog(a, "2-meeting-link", v) { a.editMeetingLink("WIA2001", "LECTURE") {} }?.dismiss()
            }
            step("attendance picker ${v.id}") {
                val a = open(CoursesActivity::class.java, v)
                dialog(a, "2-attendance-picker", v) { AttendancePicker.openForCourse(a, "WIA2001", 152) {} }?.dismiss()
            }
            step("set occ ${v.id}") {
                val a = open(CoursesActivity::class.java, v, Intent(ctx, CoursesActivity::class.java).putExtra(CoursesActivity.EXTRA_CODE, "GIG1003"))
                out += Shots.capture(a, "2-course-no-occ", v)
                dialog(a, "2-set-occ", v) { a.window.decorView.findViewWithTag<View>("guide:occ").performClick() }?.dismiss()
            }
            step("short names ${v.id}") {
                val a = open(CoursesActivity::class.java, v)
                dialog(a, "2-short-names", v) { tapText(a.window.decorView, "Short names") }?.dismiss()
            }
            step("clear all ${v.id}") {
                val a = open(NotificationsActivity::class.java, v)
                dialog(a, "2-clear-all", v) { call(a, "confirmClear") }?.dismiss()
            }
            step("ai key ${v.id}") {
                val a = open(SettingsActivity::class.java, v)
                dialog(a, "2-ai-key", v) { call(a, "showAiDialog") }?.dismiss()
            }
            step("settings sections ${v.id}") {
                val a = open(SettingsActivity::class.java, v)
                val heads = Shots.all(a.window.decorView) { h ->
                    h is LinearLayout && h.hasOnClickListeners() && h.contentDescription?.contains(':') == true && h.minimumHeight > 0
                }
                for (h in heads) {
                    val slug = h.contentDescription.toString().substringBefore(':').lowercase().replace(Regex("[^a-z]+"), "-").trim('-')
                    h.performClick(); Shots.idle()
                    out += Shots.capture(a, "2-set-$slug", v)
                    h.performClick(); Shots.idle()
                }
            }
        }
        Shots.write(out, "stage2.json")
        java.io.File(Shots.outDir, "stage2-errors.txt").writeText(log.toString())
    }

    /** Makes the phone look like it has a speech service, so Oli shows the mic button. */
    private fun fakeSpeech() {
        val pm = org.robolectric.Shadows.shadowOf(ctx.packageManager)
        val cn = android.content.ComponentName("com.example.speech", "com.example.speech.Rec")
        pm.addServiceIfNotPresent(cn)
        pm.addIntentFilterForService(cn, android.content.IntentFilter(android.speech.RecognitionService.SERVICE_INTERFACE))
    }

    private fun method(obj: Any, name: String, n: Int) = obj.javaClass.declaredMethods.first { it.name == name && it.parameterCount == n }.also { it.isAccessible = true }

    @Test fun stage3OliAndShuttle() {
        val out = ArrayList<Shots.Finding>()
        val log = StringBuilder()
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: Throwable) {
                val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                log.append("$name: ${c.javaClass.simpleName}: ${c.message}\n${c.stackTrace.take(8).joinToString("\n")}\n\n")
            }
        }
        fakeSpeech()
        log.append("speech available: ${Voice.available(ctx)}\n")
        Prefs(ctx).voiceInput = true
        fun p(intent: String, vararg slots: Pair<String, String>) = Assistant.Parsed(intent, 0.99f, mapOf(*slots))
        // the on-device model can't run off the phone: each answer comes from the same reply builder the model routes to
        val chats: List<Pair<String, () -> Assistant.Reply>> = listOf(
            "When is my next class?" to { Assistant.nextClass(ctx, p("next_class")) },
            "What's due this week?" to { Assistant.deadlines(ctx, p("deadlines", "DATE" to "this week"), "What's due this week?") },
            "What classes do I have tomorrow?" to { Assistant.classesOn(ctx, p("classes_on", "DATE" to "tomorrow"), "What classes do I have tomorrow?") },
            "Bus from KK13 to FSKTM" to { Assistant.route(ctx, p("route"), "Bus from KK13 to FSKTM") },
            "do my essay for WIA2001" to { method(Assistant, "schoolwork", 2).invoke(Assistant, ctx, p("schoolwork")) as Assistant.Reply },
            "I feel really stressed about exams" to { Assistant.answer(ctx, "I feel really stressed about exams") },
            "someone is following me help" to { Assistant.answer(ctx, "someone is following me help") },
        )
        for (v in Shots.ALL) {
            step("oli welcome ${v.id}") {
                val a = open(AssistantActivity::class.java, v)
                out += Shots.capture(a, "3-oli-welcome", v, full = false)
                method(a, "micLook", 1).invoke(a, true); Shots.idle()
                out += Shots.capture(a, "3-oli-listening", v, full = false)
                method(a, "micLook", 1).invoke(a, false); Shots.idle()
                val before = latest()
                method(a, "micAllowed", 0).invoke(a); Shots.idle()
                val d = latest()
                if (d != null && d !== before && d.isShowing) { out += Shots.captureDialog(a, d, "3-oli-mic-ask", v); d.dismiss() }
                else log.append("mic ask ${v.id}: no dialog\n")
            }
            // three chats: classes and deadlines; bus, coursework and a caring reply; an emergency
            for ((n, range) in listOf(0..2, 3..5, 6..6).withIndex()) step("oli chat ${n + 1} ${v.id}") {
                val a = open(AssistantActivity::class.java, v)
                val bubble = method(a, "bubble", 2)
                val show = method(a, "show", 2)
                for ((q, r) in chats.slice(range)) {
                    bubble.invoke(a, q, true)
                    val reply = try { r() } catch (e: Throwable) { log.append("oli '$q' ${v.id}: ${e.javaClass.simpleName}: ${e.message}\n"); null }
                    if (reply != null) show.invoke(a, reply, q)
                    Shots.idle()
                }
                out += Shots.capture(a, "3-oli-chat${n + 1}", v)
            }
            step("shuttle navigate ${v.id}") {
                val a = open(ShuttleActivity::class.java, v, Intent(ctx, ShuttleActivity::class.java)
                    .putExtra(ShuttleActivity.EXTRA_FROM, "KK13").putExtra(ShuttleActivity.EXTRA_TO, "FSKTM"))
                out += Shots.capture(a, "3-shuttle-navigate", v)
            }
            step("shuttle empty ${v.id}") {
                out += Shots.capture(open(ShuttleActivity::class.java, v), "3-shuttle-start", v)
            }
            step("shuttle explore ${v.id}") {
                val a = open(ShuttleActivity::class.java, v, Intent(ctx, ShuttleActivity::class.java)
                    .putExtra(ShuttleActivity.EXTRA_ROUTE, "AB").putExtra(ShuttleActivity.EXTRA_FROM, "KK13"))
                out += Shots.capture(a, "3-shuttle-explore", v)
            }
            // the other screens reached from Home, Courses and Settings
            step("materials ${v.id}") {
                out += Shots.capture(open(MaterialsActivity::class.java, v, Intent(ctx, MaterialsActivity::class.java)
                    .putExtra(MaterialsActivity.EXTRA_ID, 152L).putExtra(MaterialsActivity.EXTRA_CODE, "WIA2001")), "3-materials", v)
            }
            step("sections ${v.id}") {
                out += Shots.capture(open(SectionsActivity::class.java, v, Intent(ctx, SectionsActivity::class.java)
                    .putExtra(SectionsActivity.EXTRA_ID, 152L).putExtra(SectionsActivity.EXTRA_NAME, "WIA2001 Database")), "3-sections", v)
            }
            step("attendance ${v.id}") { out += Shots.capture(open(AttendanceActivity::class.java, v), "3-attendance", v) }
            step("account ${v.id}") { out += Shots.capture(open(AccountActivity::class.java, v), "3-account", v) }
            step("catalog ${v.id}") { out += Shots.capture(open(CatalogActivity::class.java, v), "3-catalog", v) }
            step("feedback ${v.id}") { out += Shots.capture(open(FeedbackActivity::class.java, v), "3-feedback", v) }
        }
        Shots.write(out, "stage3.json")
        java.io.File(Shots.outDir, "stage3-errors.txt").writeText(log.toString())
    }

    /** Keeps only the calendar entries [keep] says yes to (the sample student's classes are in state.json "cal"). */
    private fun keepClasses(keep: (org.json.JSONObject) -> Boolean) {
        val f = java.io.File(ctx.filesDir, "state.json")
        val st = org.json.JSONObject(f.readText())
        val cal = st.getJSONArray("cal")
        val out = org.json.JSONArray()
        for (i in 0 until cal.length()) cal.getJSONObject(i).let { if (keep(it)) out.put(it) }
        f.writeText(st.put("cal", out).toString())
    }

    /** A placed widget drawn at [wDp]×[hDp] on a plain wallpaper, as the launcher would size it. */
    private fun widgetShot(provider: Class<out android.appwidget.AppWidgetProvider>, layout: Int, wDp: Int, hDp: Int,
                           wall: Int, name: String, v: Shots.Variation, refresh: () -> Unit): List<Shots.Finding> {
        val mgr = android.appwidget.AppWidgetManager.getInstance(ctx)
        val sh = org.robolectric.Shadows.shadowOf(mgr)
        val id = sh.createWidget(provider, layout)
        mgr.updateAppWidgetOptions(id, android.os.Bundle().apply {
            putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, wDp); putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp)
            putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, hDp); putInt(android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp)
        })
        refresh(); Shots.idle()
        val w = sh.getViewFor(id)
        (w.parent as? ViewGroup)?.removeView(w)
        val d = ctx.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val frame = android.widget.FrameLayout(ctx).apply { setBackgroundColor(wall); setPadding(pad, pad, pad, pad) }
        frame.addView(w, android.widget.FrameLayout.LayoutParams((wDp * d).toInt(), (hDp * d).toInt()))
        val fw = (wDp * d).toInt() + 2 * pad; val fh = (hDp * d).toInt() + 2 * pad
        frame.measure(View.MeasureSpec.makeMeasureSpec(fw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(fh, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, fw, fh)
        val r = Shots.captureWindow(frame, name, v)
        return r
    }

    @Test fun stage4Widgets() {
        val out = ArrayList<Shots.Finding>()
        val log = StringBuilder()
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: Throwable) {
                val c = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
                log.append("$name: ${c.javaClass.simpleName}: ${c.message}\n${c.stackTrace.take(8).joinToString("\n")}\n\n")
            }
        }
        val dark = 0xFF2B3440.toInt(); val light = 0xFFD9E2EC.toInt()
        // the launcher draws widgets with the phone's own font size, not the app's Text size
        val normal = Shots.Variation("light", "Phone font normal", 1, 0, false); val big = Shots.Variation("large", "Phone font 1.3×", 1, 0, false)
        val sizes = listOf("2x1" to (176 to 80), "2x2" to (176 to 176), "4x2" to (360 to 176))
        val states = listOf<Pair<String, () -> Unit>>(
            "live" to { },
            "upcoming" to { keepClasses { c -> c.optLong("timestart") > System.currentTimeMillis() / 1000 }; ctx.getSharedPreferences("timetable", 0).edit().clear().commit() },
            "none" to { keepClasses { false }; ctx.getSharedPreferences("timetable", 0).edit().clear().commit() },
            "loggedout" to { Prefs(ctx).clearToken() },
        )
        for ((fv, scale) in listOf(normal to 1f, big to 1.3f)) {
            org.robolectric.RuntimeEnvironment.setFontScale(scale)
            for ((st, prep) in states) {
                Shots.seed(ctx); Shots.apply(ctx, normal)
                step("next class $st ${fv.id}") {
                    prep()
                    for ((sz, wh) in sizes) out += widgetShot(NextClassWidget::class.java, R.layout.widget_next_class, wh.first, wh.second,
                        if (st == "live") dark else light, "4-next-$st-$sz", fv) { NextClassWidget.updateAll(ctx) }
                }
            }
            Shots.seed(ctx); Shots.apply(ctx, normal)
            for ((sz, wh) in listOf("1x2" to (88 to 176), "2x2" to (176 to 176), "4x2" to (360 to 176), "2x4" to (176 to 360), "4x1" to (360 to 80)))
                step("links $sz ${fv.id}") {
                    out += widgetShot(UmLinksWidget::class.java, R.layout.widget_links, wh.first, wh.second, dark, "4-links-$sz", fv) { UmLinksWidget.updateAll(ctx) }
                }
        }
        org.robolectric.RuntimeEnvironment.setFontScale(1f)
        Shots.write(out, "stage4.json")
        java.io.File(Shots.outDir, "stage4-errors.txt").writeText(log.toString())
    }
}
