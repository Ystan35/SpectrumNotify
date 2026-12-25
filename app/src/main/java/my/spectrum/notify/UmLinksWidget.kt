package my.spectrum.notify

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.TypedValue
import android.widget.RemoteViews

/**
 * Home-screen widget: your UM links as a grid of tiles. Resize it and the grid follows (1x2, 2x2, 2x3, 2x4, and the
 * wide ways round). The picture opens the app, the pencil opens Settings → UM links; every widget shows that same list, updated on each edit.
 */
class UmLinksWidget : SceneWidget() {
    // as before: a links grid counts its rows from the taller of the launcher's two heights
    override val heightOption get() = AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT

    override fun views(p: Pass, id: Int, wDp: Int, hDp: Int): RemoteViews {
        if (!p.loggedIn) return AppWidgets.draw(p, AppWidgets.loggedOut(p), wDp, hDp)
        val ctx = p.ctx
        val links = Shortcuts.all(ctx)
        val g = grid(wDp, hDp, links.size)
        // the tiles are 48dp with 6dp between at least; what is left above them is the picture and the pencil
        val top = if (g.iconsOnly) 3 else (hDp - g.rows * 54 - 6).coerceAtMost(if (hDp >= 220) 84 else 60)
        val v = AppWidgets.frame(p, wDp, if (g.iconsOnly) 0 else top - 10, tile = !g.iconsOnly)
        // the tiles bring 3dp of margin: their edge is the same 12dp as everything else
        AppWidgets.body(p, v, 9, if (g.iconsOnly) 3 else top - 3, 9, 3)
        if (!g.iconsOnly) with(AppWidgets) {
            v.show(R.id.w_tile, true)
            v.tint(R.id.w_tile_bg, p.pal.surface)
            v.setImageViewResource(R.id.w_tile_icon, R.drawable.ic_widget_edit)
            v.tint(R.id.w_tile_icon, p.pal.primary)
            v.setContentDescription(R.id.w_tile, "Edit links")
            v.setOnClickPendingIntent(R.id.w_tile, editor(ctx, id * 100))
        }
        val tileColour = blend(p.pal.primary, p.pal.surface, 0x24)
        for (r in 0 until g.rows) {
            val row = RemoteViews(ctx.packageName, R.layout.widget_link_row)
            row.removeAllViews(R.id.widget_link_row)
            for (c in 0 until g.cols) {
                val i = r * g.cols + c
                val t = RemoteViews(ctx.packageName, R.layout.widget_link_tile)
                fun tile(icon: Int, name: String, say: String, tap: PendingIntent) {
                    t.setInt(R.id.widget_tile_bg, "setColorFilter", tileColour)
                    t.setImageViewResource(R.id.widget_tile_icon, icon)
                    t.setInt(R.id.widget_tile_icon, "setColorFilter", p.pal.primary)
                    t.setTextViewText(R.id.widget_tile_name, name)
                    t.setTextColor(R.id.widget_tile_name, p.pal.text)
                    // the name keeps inside its 48dp tile at large text
                    t.setTextViewTextSize(R.id.widget_tile_name, TypedValue.COMPLEX_UNIT_DIP, 12 * p.font.coerceAtMost(1.4f))
                    t.setViewVisibility(R.id.widget_tile_name, if (g.iconsOnly) android.view.View.GONE else android.view.View.VISIBLE)
                    t.setContentDescription(R.id.widget_tile, say)
                    t.setOnClickPendingIntent(R.id.widget_tile, tap)
                }
                when {
                    i < g.shown -> {
                        val l = links[i]
                        tile(Shortcuts.iconRes(l.icon), l.name, "Open ${l.name}", PendingIntent.getActivity(
                            ctx, id * 100 + i + 1,
                            Intent(Intent.ACTION_VIEW, Uri.parse(l.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            PICK_FLAGS,
                        ))
                    }
                    i == g.shown && (g.more || links.isEmpty()) -> {
                        val label = if (links.isEmpty()) "Add links" else "+${links.size - g.shown} more"
                        tile(R.drawable.lk_link, label, label, editor(ctx, id * 100 + 99))
                    }
                    else -> t.setViewVisibility(R.id.widget_tile, android.view.View.INVISIBLE)
                }
                row.addView(R.id.widget_link_row, t)
            }
            v.addView(R.id.w_list, row)
        }
        return v
    }

    companion object {
        private const val MAX_CELLS = 4
        private const val PICK_FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        /** Tiles that fit across / down, from the space the launcher gives (home screens differ, so not a cell count). */
        private fun fit(sizeDp: Int, chrome: Int, tile: Int): Int = ((sizeDp - chrome) / tile).coerceIn(1, MAX_CELLS)

        /** The header row: 48dp, so its two buttons have a 48dp tap area (A8). */
        private const val HEADER = 48
        /** A tile, for counting rows (B10: 72 left a 2x2 with one row of two tall tiles). */
        private const val TILE_H = 64

        /** [cols] × [rows] tiles; the first [shown] are links, then a "+N more" tile when [more]. */
        data class Grid(val cols: Int, val rows: Int, val shown: Int, val more: Boolean, val iconsOnly: Boolean)

        /**
         * The grid for a [wDp]×[hDp] widget with [count] links. Too short for the header and a row: one row of icons, no
         * header or names. One slot shows the first link (the pencil, or the app, opens the full list), never only "+N more".
         */
        fun grid(wDp: Int, hDp: Int, count: Int): Grid {
            val cols = fit(wDp, 10, 70)
            val iconsOnly = hDp < HEADER + TILE_H
            // no empty rows: when the links run out, the tiles grow to fill the widget
            val rows = fit(hDp, if (iconsOnly) 0 else HEADER, TILE_H).let { if (iconsOnly) 1 else it }
                .coerceAtMost(((count + cols - 1) / cols).coerceAtLeast(1))
            val slots = cols * rows
            // a full grid with links left over: the last tile says how many, and opens the list (not when it is the only tile)
            val more = count > slots && slots > 1
            return Grid(cols, rows, if (more) slots - 1 else minOf(count, slots), more, iconsOnly)
        }

        private fun editor(ctx: Context, requestCode: Int): PendingIntent = PendingIntent.getActivity(
            ctx, requestCode,
            Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_OPEN, "umlinks")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PICK_FLAGS,
        )
    }
}
