package my.spectrum.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/** The colour role of a widget's words. */
internal enum class Ink { TEXT, QUIET, DUE, SIGNED, ERROR }

/** A button: what it says, what a tap does, and what TalkBack says. */
internal class Tap(val label: String, val pi: PendingIntent, val say: String = label)

/** What one of the class or work widgets shows, before the size decides what fits. */
internal class Face(
    val title: String,
    val sub: String = "",
    val chip: String = "",
    val chipInk: Ink = Ink.TEXT,
    /** Over 0: the chip counts down to this moment (epoch seconds) by itself, in [countFormat]. */
    val countTo: Long = 0L,
    val countFormat: String = "%s",
    val state: String = "",
    val stateInk: Ink = Ink.QUIET,
    /** 0 to 1: the thin bar beside [state]; under 0 = none. */
    val progress: Float = -1f,
    /** "Signed at 14:03", with a tick, where the main button was. */
    val signed: String = "",
    val main: Tap? = null,
    /** The plain button: beside [main] on a wide widget, or alone. */
    val more: Tap? = null,
    /** A calm, empty state: more of the picture. */
    val big: Boolean = false,
    /** Short of room, the button stays rather than the chip. */
    val buttonFirst: Boolean = false,
)

/** One round of drawing: what every widget reads, once. Saved data only, never the network. */
internal class Pass(ctx: Context, val now: Long = System.currentTimeMillis() / 1000) {
    val ctx: Context = ctx.applicationContext
    private val prefs = Prefs(this.ctx)
    /** Not after Log out, nor before a new account's first check: what is saved may be the last account's. */
    val loggedIn = Notes.yours(this.ctx)
    val waiting = !loggedIn && prefs.loggedIn
    val font = this.ctx.resources.configuration.fontScale.coerceIn(1f, 2f)
    val theme = Palettes.byId(prefs.paletteId).id
    val pal: Palette = Palettes.byId(prefs.paletteId).of(
        when (prefs.themeMode) {
            1 -> false
            2 -> true
            else -> this.ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        },
        prefs.highContrast,
    )
    val overview: Checker.Overview by lazy { try { Checker.overview(this.ctx) } catch (_: Exception) { Checker.Overview(emptyList(), emptyList()) } }
    private val sky by lazy { Weather.sky(this.ctx) }

    /** The picture for [s]; equal sizes share one. null = it could not be drawn, and the plain colour stays. */
    fun picture(s: Strip): Bitmap? = try {
        val density = ctx.resources.displayMetrics.density
        val radius = if (Build.VERSION.SDK_INT >= 31)
            ctx.resources.getDimension(android.R.dimen.system_app_widget_background_radius) / density else 22f
        AppWidgets.picture(theme, pal, sky, s, density, radius)
    } catch (_: Throwable) { null }

    fun ink(i: Ink) = when (i) { Ink.TEXT -> pal.text; Ink.QUIET -> pal.quietText; Ink.DUE -> pal.due; Ink.SIGNED -> pal.signed; Ink.ERROR -> pal.error }
    fun px(dp: Int) = (dp * ctx.resources.displayMetrics.density + .5f).toInt()

    fun activity(code: Int, i: Intent): PendingIntent =
        PendingIntent.getActivity(ctx, code, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS)
    fun view(code: Int, url: String) = activity(code, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    fun appIntent() = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
    fun app() = activity(0, appIntent())

    companion object { const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT }
}

/** The shared part of every widget's receiver; [views] is all a widget adds. Work runs off the main thread. */
abstract class SceneWidget : AppWidgetProvider() {
    internal abstract fun views(p: Pass, id: Int, wDp: Int, hDp: Int): RemoteViews

    /** When what it shows changes by itself (epoch seconds); null = never. */
    internal open fun nextChange(p: Pass): Long? = null

    /** Which of the launcher's two heights it is laid out for. */
    internal open val heightOption get() = AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = later(ctx) { AppWidgets.drawAll(it) }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) =
        later(ctx) { AppWidgets.drawAll(it) }

    override fun onReceive(ctx: Context, intent: Intent) {
        // a class started or ended, or five minutes of one passed
        if (intent.action == AppWidgets.ACTION_TICK) later(ctx) { AppWidgets.drawAll(it) } else super.onReceive(ctx, intent)
    }

    protected fun later(ctx: Context, work: (Context) -> Unit) {
        val app = ctx.applicationContext
        val pending = goAsync()
        AppWidgets.worker.execute {
            try { work(app) } catch (_: Throwable) { } finally { pending?.finish() }
        }
    }
}

/** The home-screen widgets: the one refresh of all that are placed, their shared layout, and what fits a size. */
object AppWidgets {
    const val ACTION_TICK = "my.spectrum.notify.WIDGET_TICK"
    internal val worker = Executors.newSingleThreadExecutor()

    // Drawing takes long and depends on nothing but these arguments (fixed seeds, no clock), so a picture is kept
    // across redraws. Never recycled: a RemoteViews may still hold it.
    // lazy: the plan below is tested without Android
    private val pictures by lazy {
        object : android.util.LruCache<List<Any>, Bitmap>(4_000_000) {
            override fun sizeOf(key: List<Any>, value: Bitmap) = value.byteCount
        }
    }

    internal fun picture(theme: String, pal: Palette, sky: Sky, s: Strip, density: Float, radiusDp: Float): Bitmap {
        val key = listOf(theme, pal, sky, s, density, radiusDp)
        return pictures.get(key) ?: WidgetScene.draw(theme, pal, sky, s, density, radiusDp).also { pictures.put(key, it) }
    }

    private fun all(): List<SceneWidget> = listOf(NextClassWidget(), InClassWidget(), HandInWidget(), TodoWidget(), UmLinksWidget())

    private fun placed(ctx: Context): List<Pair<SceneWidget, IntArray>> = try {
        val mgr = AppWidgetManager.getInstance(ctx)
        all().map { it to mgr.getAppWidgetIds(ComponentName(ctx, it.javaClass)) }.filter { it.second.isNotEmpty() }
    } catch (_: Exception) { emptyList() }

    /** Redraws every placed widget. Safe to call from anywhere; with none placed it does nothing. */
    fun updateAll(ctx: Context) {
        val app = ctx.applicationContext
        if (placed(app).isEmpty()) return
        if (Looper.myLooper() == Looper.getMainLooper()) updateSoon(app)
        else try { drawAll(app) } catch (_: Exception) { }
    }

    /** The same, never on the caller's thread: a signing answer does not wait for a drawing. */
    internal fun updateSoon(app: Context) = worker.execute { try { drawAll(app) } catch (_: Throwable) { } }

    @Synchronized
    internal fun drawAll(ctx: Context, now: Long = System.currentTimeMillis() / 1000) {
        val widgets = placed(ctx)
        if (widgets.isEmpty()) return
        val mgr = AppWidgetManager.getInstance(ctx)
        val p = Pass(ctx, now)
        var next: Long? = null
        for ((widget, ids) in widgets) {
            for (id in ids) try {
                val o = mgr.getAppWidgetOptions(id)
                mgr.updateAppWidget(id, widget.views(p, id, o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110),
                    o.getInt(widget.heightOption, 110)))
            } catch (e: Throwable) {   // one widget's fault leaves the others drawn
                Guard.step(ctx, "widget: ${widget.javaClass.simpleName}") { throw RuntimeException(e) }
            }
            if (p.loggedIn) Guard.step(ctx, "widget: next change") {
                widget.nextChange(p)?.takeIf { it > now }?.let { next = min(it, next ?: it) }
            }
        }
        next?.let { tick(ctx, it) }
    }

    /** One inexact alarm that does not wake the phone, so it costs no battery. */
    private fun tick(ctx: Context, atSec: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(ctx, 7, Intent(ctx, NextClassWidget::class.java).setAction(ACTION_TICK), Pass.FLAGS)
        try { am.set(AlarmManager.RTC, atSec * 1000 + 5_000, pi) } catch (_: Exception) { }
    }

    /** Where the app saves what a widget shows. A change to any of them redraws the widgets, so no screen has to remember to. */
    private val WATCHED = listOf("todo", "settings", "shortcuts", "shorts", "weather", "timetable", "attendance", "acadcal", "login_state", "work")
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var watched: Context? = null
    private val redraw = Runnable { watched?.let { updateAll(it) } }
    /** Kept in a field: SharedPreferences only holds listeners weakly. */
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> redrawSoon() }
    /** "health" also holds each check's bookkeeping, which no widget shows. */
    private val ticked = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key.startsWith("hidden") || key.startsWith("done") || key.startsWith("dueDone")) redrawSoon()
    }

    private fun redrawSoon() {
        handler.removeCallbacks(redraw)
        handler.postDelayed(redraw, 600)   // one redraw for a run of saves
    }

    fun watch(ctx: Context) {
        watched = ctx.applicationContext
        for (n in WATCHED) watched!!.getSharedPreferences(n, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(changed)
        watched!!.getSharedPreferences("health", Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(ticked)
    }

    // ------------------------------------------------------------ what fits

    /** [pic] is the picture's height in dp, 0 = none. */
    internal data class Plan(
        val pic: Int, val chip: Boolean, val sub: Boolean, val extra: Boolean, val button: Boolean,
    )

    private fun chipBottom(f: Float) = 8 + (20 * f).toInt() + 6

    /**
     * What a [hDp] high widget shows at the phone's [font] scale, each line and button whole or not at all. In turn the
     * second line goes, the picture, the state line, then the chip; with [buttonFirst] false the button goes before the
     * chip (the countdown says more). Heights are estimates in dp.
     */
    internal fun plan(
        hDp: Int, font: Float, chip: Boolean, sub: Boolean, extra: Boolean, button: Boolean,
        big: Boolean = false, buttonFirst: Boolean = false,
    ): Plan {
        val f = font.coerceIn(1f, 2f)
        val pad = if (hDp < 110) 4 else 8
        val title = (20 * f).toInt()
        val line = (16 * f).toInt()
        if (big) {
            val room = hDp - 10 - title - (if (sub) line else 0) - (if (button) 48 else 0) - pad
            val pic = min(room, if (hDp >= 220) 188 else 102)
            if (pic >= 36) return Plan(pic, chip, sub, false, button)
        }
        val tall = if (chip) max(50, chipBottom(f) + 4) else 50
        fun need(p: Plan) = (if (p.pic > 0) p.pic + 10 else if (p.chip) chipBottom(f) + 2 else pad) + title +
            (if (p.sub) line else 0) + (if (p.extra) (18 * f).toInt() else 0) + (if (p.button) 48 else 0) + pad
        val full = listOf(
            Plan(tall, chip, sub, extra, button), Plan(tall, chip, false, extra, button),
            Plan(0, chip, sub, extra, button), Plan(0, chip, false, extra, button), Plan(0, chip, false, false, button),
        )
        val noChip = listOf(
            Plan(0, false, sub, extra, button), Plan(0, false, false, extra, button), Plan(0, false, sub, false, button), Plan(0, false, false, false, button),
        )
        val noButton = listOf(Plan(0, chip, sub, extra, false), Plan(0, chip, false, false, false))
        val order = if (buttonFirst) full + noChip + noButton else full + noButton + noChip
        val fit = order.firstOrNull { need(it) <= hDp } ?: Plan(0, false, false, false, false)
        // a tall widget gives its spare height to the picture
        return if (fit.pic > 0 && hDp >= 220) fit.copy(pic = max(fit.pic, min(98, fit.pic + hDp - need(fit)))) else fit
    }

    /** The button's text size in dp: 14 at the phone's scale, smaller where [widthDp] cannot take it, on two lines at most. */
    internal fun buttonText(label: String, widthDp: Int, font: Float): Float {
        val want = 14 * font
        val oneLine = (widthDp - 8) / (label.length * .56f)
        return if (oneLine >= 14) min(want, oneLine) else max(11f, min(want, min(19f, 2 * oneLine)))
    }

    // ------------------------------------------------------------ drawing

    internal fun RemoteViews.show(id: Int, on: Boolean) = setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
    internal fun RemoteViews.tint(id: Int, colour: Int) = setInt(id, "setColorFilter", colour)
    private fun RemoteViews.words(id: Int, text: String, colour: Int, sp: Float) {
        setTextViewText(id, text)
        setTextColor(id, colour)
        setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, sp)
    }

    /**
     * The layout every widget starts from: background, picture, and everything else hidden. A launcher draws over what
     * it already shows, so each view's visibility is said every time.
     */
    internal fun frame(p: Pass, wDp: Int, picDp: Int, chipWidth: Int = 0, tile: Boolean = false): RemoteViews {
        val v = RemoteViews(p.ctx.packageName, R.layout.widget_scene)
        v.show(R.id.w_bg, true)
        v.tint(R.id.w_bg, p.pal.surface)
        val picture = if (picDp > 0) p.picture(Strip(wDp, picDp, if (chipWidth > 0) 12 + chipWidth else 0, chipBottom(p.font), tile)) else null
        v.show(R.id.w_scene, picture != null)
        if (picture != null) v.setImageViewBitmap(R.id.w_scene, picture)
        for (id in listOf(R.id.w_title, R.id.w_sub, R.id.w_progress, R.id.w_signed, R.id.w_actions, R.id.w_chip, R.id.w_tile)) v.show(id, false)
        v.removeAllViews(R.id.w_list)
        v.setOnClickPendingIntent(android.R.id.background, p.app())
        return v
    }

    internal fun body(p: Pass, v: RemoteViews, left: Int, top: Int, right: Int, bottom: Int) =
        v.setViewPadding(R.id.w_body, p.px(left), p.px(top), p.px(right), p.px(bottom))

    /** The chip, still or counting. */
    internal fun chip(p: Pass, v: RemoteViews, text: String, ink: Ink, countTo: Long = 0L, format: String = "%s") {
        v.show(R.id.w_chip, true)
        v.tint(R.id.w_chip_bg, p.pal.surface)
        val counts = countTo > p.now
        v.show(R.id.w_chip_count, counts)
        v.show(R.id.w_chip_text, !counts)
        if (counts) {
            v.setChronometer(R.id.w_chip_count, SystemClock.elapsedRealtime() + (countTo - p.now) * 1000, format, true)
            v.setChronometerCountDown(R.id.w_chip_count, true)
            v.setTextColor(R.id.w_chip_count, p.ink(ink))
            v.setTextViewTextSize(R.id.w_chip_count, TypedValue.COMPLEX_UNIT_SP, 14f)
        } else v.words(R.id.w_chip_text, text, p.ink(ink), 14f)
    }

    internal fun title(p: Pass, v: RemoteViews, text: String, sp: Float) {
        v.show(R.id.w_title, true)
        v.words(R.id.w_title, text, p.pal.text, sp)
    }

    internal fun sub(p: Pass, v: RemoteViews, text: String, sp: Float) {
        v.show(R.id.w_sub, text.isNotEmpty())
        v.words(R.id.w_sub, text, p.pal.quietText, sp)
    }

    /** [face] on a widget of [wDp]×[hDp]. */
    internal fun draw(p: Pass, face: Face, wDp: Int, hDp: Int): RemoteViews {
        val wide = wDp >= 250
        val hasChip = face.chip.isNotEmpty() || face.countTo > p.now
        val hasExtra = face.state.isNotEmpty() || face.progress >= 0f
        val hasButton = face.main != null || face.more != null || face.signed.isNotEmpty()
        val plan = plan(hDp, p.font, hasChip, face.sub.isNotEmpty(), hasExtra, hasButton, face.big, face.buttonFirst)
        val sample = if (face.countTo > p.now) face.countFormat.replace("%s", "0:00:00") else face.chip
        val chipWidth = if (plan.chip) (sample.length * .58f * 14 * p.font).toInt() + 16 else 0
        val v = frame(p, wDp, plan.pic, chipWidth)
        val pad = if (hDp < 110) 4 else 8
        body(p, v, 12, if (plan.pic > 0) plan.pic + 10 else if (plan.chip) chipBottom(p.font) + 2 else pad, 12, pad)
        if (plan.chip) chip(p, v, face.chip, face.chipInk, face.countTo, face.countFormat)
        title(p, v, face.title, if (wide || face.big) 18f else 16f)
        sub(p, v, if (plan.sub) face.sub else "", if (wide) 13f else 12f)
        if (plan.extra) {
            v.show(R.id.w_progress, true)
            v.show(R.id.w_state, face.state.isNotEmpty())
            v.words(R.id.w_state, face.state, p.ink(face.stateInk), 12f)
            v.show(R.id.w_bar, face.progress >= 0f)
            if (face.progress >= 0f) v.setImageViewBitmap(R.id.w_bar, bar(p, face.progress))
        }
        if (!plan.button) return v
        if (face.signed.isNotEmpty()) {
            v.show(R.id.w_signed, true)
            v.tint(R.id.w_signed_icon, p.pal.signed)
            v.words(R.id.w_signed_text, face.signed, p.pal.signed, 14f)
            return v
        }
        val main = face.main
        // "Course page" goes beside the main button only where both stay whole
        val more = face.more?.takeIf { main == null || wide }
        v.show(R.id.w_actions, main != null || more != null)
        v.show(R.id.w_main, main != null)
        if (main != null) {
            v.tint(R.id.w_main_bg, p.pal.primary)
            val width = wDp - 24 - if (more != null) (more.label.length * 8 * p.font).toInt() + 8 else 0
            v.setTextViewText(R.id.w_main_text, main.label)
            v.setTextColor(R.id.w_main_text, p.pal.onPrimary)
            v.setTextViewTextSize(R.id.w_main_text, TypedValue.COMPLEX_UNIT_DIP, buttonText(main.label, width, p.font))
            v.setContentDescription(R.id.w_main, main.say)
            v.setOnClickPendingIntent(R.id.w_main, main.pi)
        }
        v.show(R.id.w_more, more != null)
        if (more != null) {
            v.setTextViewText(R.id.w_more, more.label)
            v.setTextColor(R.id.w_more, p.pal.primary)
            v.setTextViewTextSize(R.id.w_more, TypedValue.COMPLEX_UNIT_DIP, buttonText(more.label, if (main == null) wDp - 24 else 140, p.font))
            v.setViewPadding(R.id.w_more, if (main == null) 0 else p.px(10), 0, 0, 0)
            v.setContentDescription(R.id.w_more, more.say)
            v.setOnClickPendingIntent(R.id.w_more, more.pi)
        }
        return v
    }

    private fun bar(p: Pass, done: Float): Bitmap {
        val w = 200
        val full = (w * done.coerceIn(0f, 1f)).toInt()
        val rest = Ui.tint(p.pal.text, 0x38)
        return Bitmap.createBitmap(IntArray(w) { if (it < full) p.pal.primary else rest }, w, 1, Bitmap.Config.ARGB_8888)
    }

    /** Signed out: one line, and a tap opens the app. Nothing of the account stays on the widget. */
    internal fun loggedOut(p: Pass) = Face(if (p.waiting) "Checking your account" else p.ctx.getString(R.string.widget_not_logged_in), big = true)
}
