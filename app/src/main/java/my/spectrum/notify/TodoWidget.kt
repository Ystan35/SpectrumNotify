package my.spectrum.notify

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.net.Uri
import android.util.TypedValue
import android.widget.RemoteViews

/**
 * Home-screen widget: today's list, the same as Home's To do card ([TodayList]). Rows tick and untick in place, "+"
 * opens the app's add window. A tick on a deadline is the card's "Mark as done": it stays on this phone.
 */
class TodoWidget : SceneWidget() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION_ROW) return super.onReceive(ctx, intent)
        later(ctx) { tapped(it, intent); AppWidgets.drawAll(it) }
    }

    override fun nextChange(p: Pass): Long = localDt(p.now).toLocalDate().plusDays(1).atStartOfDay(zone()).toEpochSecond()

    override fun views(p: Pass, id: Int, wDp: Int, hDp: Int): RemoteViews {
        if (!p.loggedIn) return AppWidgets.draw(p, AppWidgets.loggedOut(p), wDp, hDp)
        val ctx = p.ctx
        val items = TodayList.of(ctx, p.now, p.overview.due)
        val left = items.count { !it.done }
        val wide = wDp >= 250
        val compact = hDp < 110
        val calm = left == 0   // nothing on, or all ticked: a short word and more of the picture
        val title = (20 * p.font).toInt()
        val pic = when {
            compact -> 0
            calm -> minOf(hDp - title - (16 * p.font).toInt() - 18, if (hDp >= 220) 188 else 102).takeIf { it >= 36 } ?: 0
            else -> maxOf(if (hDp >= 220) 98 else 56, (20 * p.font).toInt() + 18).takeIf { it + 54 <= hDp } ?: 0
        }
        val chip = when {
            compact -> ""
            items.isEmpty() -> ""
            calm -> "All done"
            wide -> "$left left today"
            else -> "$left left"
        }
        val chipWidth = if (chip.isEmpty()) 0 else (chip.length * .58f * 14 * p.font).toInt() + 16
        val v = AppWidgets.frame(p, wDp, pic, chipWidth, tile = !compact)
        val top = when { pic > 0 && calm -> pic + 10; pic > 0 -> pic; compact -> 4; else -> 56 }
        AppWidgets.body(p, v, 12, top, 12, if (compact) 4 else 6)
        if (chip.isNotEmpty()) AppWidgets.chip(p, v, chip, if (calm) Ink.SIGNED else Ink.TEXT)
        if (!compact) with(AppWidgets) {
            v.show(R.id.w_tile, true)
            v.tint(R.id.w_tile_bg, p.pal.surface)
            v.setImageViewResource(R.id.w_tile_icon, R.drawable.ic_add)
            v.tint(R.id.w_tile_icon, p.pal.primary)
            v.setContentDescription(R.id.w_tile, "Add a to-do")
            v.setOnClickPendingIntent(R.id.w_tile, p.activity(ADD, p.appIntent().putExtra(MainActivity.EXTRA_ADD_TODO, true)))
        }
        if (calm) {
            AppWidgets.title(p, v, if (items.isEmpty()) "Nothing on for today" else "Nothing left today", 16f)
            AppWidgets.sub(p, v, when {
                compact -> ""
                items.isEmpty() -> "Tap + to add a to-do"
                wide -> "You ticked off all ${items.size}"
                else -> "${items.size} of ${items.size} done"
            }, if (wide) 13f else 12f)
            return v
        }
        val (shown, more) = rows(items.size, maxOf(1, (hDp - top - if (compact) 4 else 6) / 48))
        val account = Todo.key(ctx)
        for (t in items.take(shown)) v.addView(R.id.w_list, row(p, t, account))
        if (more > 0) {
            val r = blank(p)
            r.setTextViewText(R.id.w_label, "+$more more")
            r.setTextColor(R.id.w_label, p.pal.primary)
            r.setContentDescription(R.id.w_row, "$more more, open the app")
            r.setOnClickPendingIntent(R.id.w_row, p.app())
            v.addView(R.id.w_list, r)
        }
        return v
    }

    private fun blank(p: Pass): RemoteViews {
        val r = RemoteViews(p.ctx.packageName, R.layout.widget_todo_row)
        r.setTextViewTextSize(R.id.w_label, TypedValue.COMPLEX_UNIT_SP, 14f)
        // two lines where both fit the row whole
        r.setInt(R.id.w_label, "setMaxLines", if (p.font <= 1.2f) 2 else 1)
        r.setViewVisibility(R.id.w_box_tick, android.view.View.GONE)
        return r
    }

    private fun row(p: Pass, t: TodayTask, account: String): RemoteViews {
        val r = blank(p)
        r.setTextViewText(R.id.w_label, t.title)
        r.setTextColor(R.id.w_label, if (t.done) p.pal.quietText else p.pal.text)
        r.setInt(R.id.w_label, "setPaintFlags", Paint.ANTI_ALIAS_FLAG or if (t.done) Paint.STRIKE_THRU_TEXT_FLAG else 0)
        r.setImageViewResource(R.id.w_box, if (t.done) R.drawable.widget_disc else R.drawable.widget_ring)
        r.setInt(R.id.w_box, "setColorFilter", if (t.done) p.pal.signed else p.pal.quietText)
        if (t.done) {
            r.setViewVisibility(R.id.w_box_tick, android.view.View.VISIBLE)
            r.setInt(R.id.w_box_tick, "setColorFilter", p.pal.surface)
        }
        // what Spectrum says is handed in stays ticked, as on the card
        if (t.handedIn > 0) {
            r.setContentDescription(R.id.w_row, "Handed in: ${t.title}")
            r.setOnClickPendingIntent(R.id.w_row, p.app())
        } else {
            r.setContentDescription(R.id.w_row, (if (t.done) "Untick " else "Tick off ") + t.title)
            r.setOnClickPendingIntent(R.id.w_row, tap(p.ctx, t, account))
        }
        return r
    }

    companion object {
        const val ACTION_ROW = "my.spectrum.notify.WIDGET_TODO"
        private const val ADD = 401

        /** How many of [total] items show in [slots] rows, and how many the last row says are left out (0 = no such row). */
        internal fun rows(total: Int, slots: Int): Pair<Int, Int> = when {
            slots <= 0 -> 0 to 0
            total <= slots -> total to 0
            slots == 1 -> 1 to 0   // the one row is an item; the chip says how many are left
            else -> (slots - 1) to (total - slots + 1)
        }

        /** A tap says what it wants (not "the other way"), so two taps do no harm. */
        private fun tap(ctx: Context, t: TodayTask, account: String): PendingIntent {
            val own = t.own
            val due = t.due
            val id = own?.id ?: due?.eventId ?: 0L
            val i = Intent(ctx, TodoWidget::class.java).setAction(ACTION_ROW)
                .setData(Uri.parse("spectrumnotify://todo/${if (own != null) "own" else "due"}/$id/${due?.ts ?: 0L}/${!t.done}"))
                .putExtra("account", account)
            return PendingIntent.getBroadcast(ctx, 0, i, Pass.FLAGS)
        }

        /** A row's tap. A row drawn for another account, or for something that is gone, changes nothing. */
        internal fun tapped(ctx: Context, i: Intent) {
            if (!Notes.yours(ctx) || i.getStringExtra("account") != Todo.key(ctx)) return
            val parts = i.data?.pathSegments ?: return
            val id = parts.getOrNull(1)?.toLongOrNull() ?: return
            val done = parts.getOrNull(3) == "true"
            if (parts[0] == "own") {
                if (done) Todo.tick(ctx, id) else Todo.untick(ctx, id)
                return
            }
            val ts = parts.getOrNull(2)?.toLongOrNull() ?: return
            val due = TodayList.of(ctx).firstOrNull { it.handedIn == 0L && it.due?.eventId == id && it.due.ts == ts }?.due ?: return
            Checker.setTaskDone(ctx, due.name, done, due.eventId, due.ts)
        }
    }
}
