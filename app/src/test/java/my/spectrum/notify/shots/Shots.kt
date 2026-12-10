package my.spectrum.notify

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZonedDateTime

/** UI review (local only): a sample UM student, screen capture to PNG, and measured checks on what was drawn. */
object Shots {
    val outDir: File by lazy { File(System.getProperty("shotDir") ?: "/tmp/uishots").apply { mkdirs() } }

    data class Variation(val id: String, val label: String, val theme: Int, val textScale: Int, val bigTouch: Boolean)

    val LIGHT = Variation("light", "Light", 1, 0, false)
    val DARK = Variation("dark", "Dark", 2, 0, false)
    val LARGE = Variation("large", "Light, large text + big touch", 1, 2, true)
    val LARGE_DARK = Variation("large-dark", "Dark, large text + big touch", 2, 2, true)
    val ALL = listOf(LIGHT, DARK, LARGE)

    fun apply(ctx: Context, v: Variation) {
        val p = Prefs(ctx)
        p.themeMode = v.theme
        p.textScale = v.textScale
        p.bigTouch = v.bigTouch
        Ui.setup(ctx)
    }

    // ------------------------------------------------------------------ the sample student
    val zone get() = zone()
    val today: LocalDate get() = LocalDate.now(zone())
    private val cal = JSONArray()
    private var nextId = 1L

    data class Course(val id: Long, val code: String, val name: String)
    val courses = listOf(
        Course(152, "WIA2001", "DATABASE"),
        Course(153, "WIX1002", "FUNDAMENTALS OF PROGRAMMING"),
        Course(154, "WIA2010", "HUMAN COMPUTER INTERACTION"),
        Course(155, "GIG1003", "BASIC ENTREPRENEURSHIP CULTURE"),
    )
    private fun course(code: String) = courses.first { it.code == code }
    private fun courseJson(c: Course) = JSONObject().put("id", c.id).put("shortname", c.code).put("fullname", "${c.code} ${c.name} (OCC 6)")

    private fun epoch(d: LocalDate, min: Int) = d.atTime(min / 60, min % 60).atZone(zone()).toEpochSecond()

    private fun session(code: String, d: LocalDate, start: Int, minutes: Int, name: String) {
        val c = course(code)
        cal.put(JSONObject().put("id", nextId++).put("name", name).put("modulename", "attendance").put("eventtype", "attendance")
            .put("timestart", epoch(d, start)).put("timeduration", minutes * 60L).put("course", courseJson(c))
            .put("url", "https://spectrum.um.edu.my/mod/attendance/view.php?id=${900 + nextId}"))
    }

    /** Teaching today and tomorrow, a class running now, deadlines soon, own events, a notification history. */
    fun seed(ctx: Context) {
        DataStamp.resetForTest()
        val p = Prefs(ctx)
        p.site = "https://spectrum.um.edu.my"
        p.saveToken("ui-review-not-a-real-token")
        p.userName = "Tan Yong Sheng"
        p.lastRun = "OK"
        p.quietStart = 0; p.quietEnd = 0
        p.buildVersionCode = 105
        p.whatsNewSeen = 104
        p.aiKey = "sk-ui-review"
        p.myGroups = "WIA2001:occ6, WIX1002:occ6, WIA2010:occ6"
        ctx.getSharedPreferences("guide", 0).edit().putString("stage", "done").commit()

        val now = LocalDateTime.now(zone())
        val nowMin = now.hour * 60 + now.minute
        // a class that started 30 min ago, and one later today (or early tomorrow when it is late)
        val liveStart = ((nowMin - 30) / 30) * 30
        val t1 = today.plusDays(1)
        session("WIA2001", today, liveStart, 120, "Attendance (Lecture)")
        session("WIX1002", today, minOf(liveStart + 240, 22 * 60), 120, "Attendance")
        session("WIA2010", t1, 10 * 60, 120, "Attendance Lecture")
        session("GIG1003", t1, 15 * 60, 120, "Attendance")
        session("WIX1002", t1.plusDays(1), 8 * 60, 120, "Attendance (Lab)")
        // UM timetable entries for the same classes (as picked from the UM list)
        fun um(code: String, kind: SlotKind, d: LocalDate, start: Int, end: Int, room: String) =
            Timetable.saveManual(ctx, "cat-$code-${kind.tag}-6-0-${d.dayOfWeek.value}", code, "${kind.label} Occ 6", listOf(d.dayOfWeek.value), start, end, kind, room)
        um("WIA2001", SlotKind.LECTURE, today, liveStart, liveStart + 120, "BK2")
        um("WIX1002", SlotKind.TUTORIAL, today, minOf(liveStart + 240, 22 * 60), minOf(liveStart + 360, 24 * 60 - 1), "MM4")
        um("WIA2010", SlotKind.LECTURE, t1, 10 * 60, 12 * 60, "DK1")
        um("GIG1003", SlotKind.CLASS, t1, 15 * 60, 17 * 60, "Online")
        um("WIX1002", SlotKind.LAB, t1.plusDays(1), 8 * 60, 10 * 60, "Makmal 3")

        val nowS = System.currentTimeMillis() / 1000
        fun deadline(id: Long, code: String, name: String, inSec: Long) = JSONObject().put("id", id).put("name", name)
            .put("timesort", nowS + inSec).put("course", courseJson(course(code))).put("modulename", "assign")
            .put("url", "https://spectrum.um.edu.my/mod/assign/view.php?id=$id")
        val deadlines = JSONArray()
            .put(deadline(7001, "WIX1002", "Lab 5 submission: loops and arrays", 3 * 3600))
            .put(deadline(7002, "WIA2001", "Assignment 2: ER diagram for the library system", 2 * 86400 + 4000))
            .put(deadline(7003, "WIA2010", "Persona and scenario report (group)", 6 * 86400))
        val st = JSONObject().put("cal", cal).put("deadlines", deadlines)
            .put("courses", JSONArray(courses.map { courseJson(it) }))
            // Occ groups seen on Spectrum: Home asks to confirm the ones not confirmed yet (GIG1003)
            .put("occ_seen", JSONObject().apply { courses.forEach { put(it.id.toString(), JSONArray(listOf("${it.code} Occ 6", "${it.code} Occ 7"))) } })
        File(ctx.filesDir, "state.json").writeText(st.toString())

        Events.save(ctx, Events.Event(1, "Group meeting: HCI report", "Library level 2", t1, 20 * 60, 21 * 60, Events.REPEAT_NONE, listOf(15)))
        Events.save(ctx, Events.Event(2, "UM Hackathon", "", today.plusDays(3), 0, 0, Events.REPEAT_NONE, emptyList(), allDay = true, endDate = today.plusDays(4)))
        Events.save(ctx, Events.Event(3, "Badminton", "", today.minusDays(1), 18 * 60, 19 * 60 + 30, Events.REPEAT_WEEKLY, listOf(30), color = 3))

        val log = listOf(
            Triple("Upcoming class in ~10 min: WIA2001 Lecture · BK2", "Database, Lecture Occ 6. In person.", listOf("Attendance" to "https://spectrum.um.edu.my/mod/attendance/view.php?id=1")),
            Triple("WIX1002: 2 new", "New file: Lab 5 brief.pdf\nNew file: Arrays and loops (slides).pptx", listOf("Open course" to "https://spectrum.um.edu.my/course/view.php?id=153")),
            Triple("WIA2001: 1 new", "Announcement: Assignment 2 deadline moved to Friday 11:59 pm. Please check the forum for the updated rubric.", emptyList()),
            Triple("Bring an umbrella", "Thunderstorms likely from 3 pm near UM (80%).", emptyList()),
            Triple("Due in ~3h: Lab 5 submission", "Fundamentals of Programming\nDue: Thu 10 Dec 23:59", listOf("Open task" to "https://spectrum.um.edu.my/mod/assign/view.php?id=7001")),
            Triple("WIA2001 has started: sign your attendance", "Database\nStarted 09:00. Open the attendance page and mark yourself present (until 11:00).", listOf("Sign attendance" to "https://spectrum.um.edu.my/mod/attendance/view.php?id=1")),
            Triple("Good morning - Thu 10 Dec", "3 classes today\n\nNEXT UP\n09:00  WIA2001: Database", emptyList()),
        )
        for ((t, b, btn) in log) NotifyLog.add(ctx, "notif", t, b, btn)
        NotifyLog.sys(ctx, "Check OK")
    }

    // ------------------------------------------------------------------ capture
    fun idle() = repeat(3) { ShadowLooper.idleMainLooper() }

    private fun scrollIn(v: View): ScrollView? {
        if (v is ScrollView && v.isShown && v.height > 0) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) scrollIn(v.getChildAt(i))?.let { return it }
        return null
    }

    /** The whole screen as the phone shows it, and (when it scrolls) the full length of its content. */
    fun capture(a: Activity, name: String, v: Variation, full: Boolean = true): List<Finding> {
        idle()
        val root = a.window.decorView
        val w = root.width; val h = root.height
        val out = ArrayList<Finding>()
        save(root, "$name--${v.id}--screen", w, h)
        out += check(root, name, v, "screen")
        val sv = scrollIn(root)
        if (full && sv != null && sv.childCount > 0) {
            val extra = sv.getChildAt(0).height - (sv.height - sv.paddingTop - sv.paddingBottom)
            if (extra > 4) {
                val fh = minOf(h + extra, 20000)
                root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(fh, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, w, fh)
                save(root, "$name--${v.id}--full", w, fh)
                out += check(root, name, v, "full")
                root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, w, h)
            }
        }
        return out
    }

    /** A dialog or sheet: its own window. */
    fun captureWindow(view: View, name: String, v: Variation): List<Finding> {
        idle()
        save(view, "$name--${v.id}--screen", view.width, view.height)
        return check(view, name, v, "screen")
    }

    /**
     * A dialog as the phone shows it: the screen behind, dimmed, and the dialog window on top where its gravity puts it.
     * Also a "-alone" shot at the dialog's full content height when it scrolls.
     */
    fun captureDialog(a: Activity, d: android.app.Dialog, name: String, v: Variation): List<Finding> {
        idle()
        val screen = a.window.decorView
        val dv = d.window!!.decorView
        val sw = screen.width; val sh = screen.height
        if (dv.width == 0 || dv.height == 0) {
            dv.measure(View.MeasureSpec.makeMeasureSpec(sw, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(sh, View.MeasureSpec.AT_MOST))
            dv.layout(0, 0, dv.measuredWidth, dv.measuredHeight)
        }
        val b = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        b.eraseColor(Ui.BG)
        screen.draw(c)
        val dim = d.window!!.attributes.dimAmount.takeIf { it > 0f } ?: 0.6f
        c.drawColor(Color.argb((dim * 255).toInt(), 0, 0, 0))
        val g = d.window!!.attributes.gravity and android.view.Gravity.VERTICAL_GRAVITY_MASK
        val x = (sw - dv.width) / 2f
        val y = when (g) { android.view.Gravity.BOTTOM -> (sh - dv.height).toFloat(); android.view.Gravity.TOP -> 0f; else -> (sh - dv.height) / 2f }
        c.save(); c.translate(x, y); dv.draw(c); c.restore()
        File(outDir, "$name--${v.id}--screen.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
        val out = ArrayList(check(dv, name, v, "screen"))
        // a long dialog: its scrolling content at full length
        val sv = scrollIn(dv)
        if (sv != null && sv.childCount > 0 && sv.getChildAt(0).height > sv.height + 4) {
            val child = sv.getChildAt(0)
            val bb = Bitmap.createBitmap(child.width, child.height, Bitmap.Config.ARGB_8888)
            bb.eraseColor(Ui.BAR); child.draw(Canvas(bb))
            File(outDir, "$name--${v.id}--full.png").outputStream().use { bb.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bb.recycle()
            out += check(child, name, v, "full")
        }
        return out
    }

    private fun save(view: View, file: String, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(Ui.BG)
        view.draw(Canvas(b))
        File(outDir, "$file.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        b.recycle()
    }

    // ------------------------------------------------------------------ measured checks
    data class Finding(val screen: String, val variation: String, val shot: String, val kind: String, val what: String,
                       val detail: String, val x: Int, val y: Int, val w: Int, val h: Int)

    private fun Finding.json() = JSONObject().put("screen", screen).put("variation", variation).put("shot", shot).put("kind", kind)
        .put("what", what).put("detail", detail).put("box", JSONArray(listOf(x, y, w, h)))

    fun write(findings: List<Finding>, file: String) =
        File(outDir, file).writeText(JSONArray(findings.distinctBy { listOf(it.screen, it.variation, it.shot, it.kind, it.what, it.x, it.y) }.map { it.json() }).toString(1))

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
    }
    fun ratio(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }
    private fun over(top: Int, under: Int): Int {
        val a = Color.alpha(top) / 255.0
        fun m(t: Int, u: Int) = (t * a + u * (1 - a)).toInt()
        return Color.rgb(m(Color.red(top), Color.red(under)), m(Color.green(top), Color.green(under)), m(Color.blue(top), Color.blue(under)))
    }

    /** Fill colours a drawable paints (a gradient gives each of its stops); null when it paints nothing solid. */
    private fun fills(d: Drawable?): List<Int>? {
        val raw = when (d) {
            null -> null
            is ColorDrawable -> listOf(d.color)
            is GradientDrawable -> d.colors?.toList() ?: d.color?.defaultColor?.let { listOf(it) }
            // a ripple's mask layer only limits the ripple; it is never painted
            is LayerDrawable -> return (0 until d.numberOfLayers).filter { d.getId(it) != android.R.id.mask }
                .firstNotNullOfOrNull { fills(d.getDrawable(it)) }
            else -> null
        } ?: return null
        // a drawable faded with setAlpha (unselected segments, pressed states) paints that much less
        val a = d!!.alpha / 255f
        return raw.map { Color.argb((Color.alpha(it) * a).toInt(), Color.red(it), Color.green(it), Color.blue(it)) }
    }

    /** What is under [v]: the fills of its parents, top to bottom, blended down to the window colour. */
    private fun backgrounds(v: View): List<Int> {
        val stack = ArrayList<List<Int>>()
        var cur: View? = v
        while (cur != null) {
            fills(cur.background)?.filter { Color.alpha(it) > 0 }?.takeIf { it.isNotEmpty() }?.let { f ->
                stack.add(f)
                if (f.all { Color.alpha(it) == 255 }) return f.let { top -> blend(stack) }
            }
            cur = cur.parent as? View
        }
        stack.add(listOf(Ui.BG))
        return blend(stack)
    }
    private fun blend(stack: List<List<Int>>): List<Int> {
        var base = stack.last()
        for (i in stack.size - 2 downTo 0) base = stack[i].flatMap { t -> base.map { over(t, it) } }
        return base.distinct()
    }

    private fun label(v: View): String = when {
        v is TextView && !v.text.isNullOrBlank() -> v.text.toString()
        !v.contentDescription.isNullOrBlank() -> "[${v.contentDescription}]"
        v is ViewGroup -> (0 until v.childCount).map { label(v.getChildAt(it)) }.firstOrNull { it.isNotEmpty() } ?: ""
        else -> ""
    }.replace('\n', ' ').take(70)

    private fun shown(v: View, root: View): Boolean {
        var cur: View? = v
        while (cur != null && cur !== root.parent) {
            if (cur.visibility != View.VISIBLE || cur.alpha < 0.05f) return false
            cur = cur.parent as? View
        }
        return v.width > 0 && v.height > 0
    }

    fun check(root: View, screen: String, v: Variation, shot: String): List<Finding> {
        val out = ArrayList<Finding>()
        val dens = root.resources.displayMetrics.density
        val touch = if (v.bigTouch) 56 else 48
        val loc = IntArray(2)
        val rloc = IntArray(2).also { root.getLocationInWindow(it) }
        fun add(view: View, kind: String, detail: String) {
            view.getLocationInWindow(loc)
            out += Finding(screen, v.id, shot, kind, label(view), detail, loc[0] - rloc[0], loc[1] - rloc[1], view.width, view.height)
        }
        fun walk(view: View) {
            if (!shown(view, root)) return
            if (view is TextView && view !is android.widget.EditText && !view.text.isNullOrBlank() && view.layout != null) {
                val sp = view.textSize / view.resources.displayMetrics.scaledDensity
                val bold = view.typeface?.isBold == true
                val large = sp >= 24f || (bold && sp >= 18.66f)
                val need = if (large) 3.0 else 4.5
                val text = view.currentTextColor
                val worst = backgrounds(view).minOf { bg -> ratio(over(text, bg), bg) }
                if (worst < need) add(view, "contrast", "%.2f:1 (needs %.1f:1), %.0f sp%s".format(worst, need, sp, if (bold) " bold" else ""))
                val l = view.layout
                val avail = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
                if (l.height > avail + 2) add(view, "clipped", "text needs ${(l.height / dens).toInt()} dp, has ${(avail / dens).toInt()} dp")
                val ell = (0 until l.lineCount).sumOf { l.getEllipsisCount(it) }
                if (ell > 0) add(view, "truncated", "$ell characters cut with …")
                if (view.maxLines in 1 until l.lineCount && view.ellipsize == null) add(view, "clipped", "${l.lineCount} lines, only ${view.maxLines} shown, no …")
                if (sp < 12f) add(view, "small-text", "%.1f sp".format(sp))
            }
            val clickable = view.hasOnClickListeners() || view.isLongClickable
            if (clickable && view.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO) {
                val wdp = view.width / dens; val hdp = view.height / dens
                if (wdp < touch - 0.5f || hdp < touch - 0.5f) add(view, "touch-target", "%.0f × %.0f dp (needs %d)".format(wdp, hdp, touch))
                if (label(view).isEmpty()) add(view, "no-label", (if (view is ImageView) "image button with no description" else "tappable with no text or description") + " (" + view.javaClass.simpleName + ")")
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    val c = view.getChildAt(i)
                    if (c.visibility == View.VISIBLE && c.width > 0 && view.clipChildren && (c.right > view.width - view.paddingRight + 2 && c.left < view.width) && view !is android.widget.HorizontalScrollView && view.javaClass.simpleName !in setOf("ScrollView", "NestedScrollView", "ViewPager", "RecyclerView"))
                        add(c, "overflow", "extends %.0f dp past its box".format((c.right - (view.width - view.paddingRight)) / dens))
                    walk(c)
                }
            }
        }
        walk(root)
        return out
    }

    // ------------------------------------------------------------------ driving screens
    fun find(root: View, test: (View) -> Boolean): View? {
        if (test(root)) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), test)?.let { return it }
        return null
    }
    fun all(root: View, test: (View) -> Boolean): List<View> {
        val out = ArrayList<View>()
        fun go(v: View) { if (test(v)) out += v; if (v is ViewGroup) for (i in 0 until v.childCount) go(v.getChildAt(i)) }
        go(root); return out
    }
    fun clickText(root: View, text: String): Boolean {
        val v = find(root) { it is TextView && it.isShown && it.text?.toString() == text && (it.hasOnClickListeners() || (it.parent as? View)?.hasOnClickListeners() == true) } ?: return false
        if (v.hasOnClickListeners()) v.performClick() else (v.parent as View).performClick()
        idle(); return true
    }
}
