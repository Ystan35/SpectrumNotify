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
}
