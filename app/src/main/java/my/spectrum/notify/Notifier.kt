package my.spectrum.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri

object Notifier {
    private const val CH_ALERT = "alerts"
    private const val CH_INFO = "info"

    private fun ensureChannels(nm: NotificationManager) {
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Class and deadline alerts", NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_INFO, "Materials and summaries", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    /** Whether an alert would really show: notifications allowed and the alerts channel not blocked. */
    fun canAlert(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CH_ALERT)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun openAppIntent(ctx: Context, ts: Long): PendingIntent {
        val i = Intent(ctx, NotificationsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(NotificationsActivity.EXTRA_TS, ts)
        return PendingIntent.getActivity(
            ctx, (System.nanoTime() and 0x7fffffff).toInt(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /**
     * buttons = (label, url), max 3. Tapping the notification opens the app on this record; buttons open links.
     * During quiet hours it is only added to the Notifications list (no pop-up), unless [ignoreQuiet].
     * [actions] are buttons that act in the app and take the place of the last link buttons; [id] makes a later push
     * replace this one; [log] false keeps a passing step out of the list; tapping opens [open] instead of the app.
     * Android takes it down after [goesAfterMs] (0 or less = it stays).
     * [join] is the class a "Join class" button belongs to, when it can be signed: that button then counts the tap.
     * [openWith] is started instead of the browser by the "Sign attendance" or "Open Spectrum page" button, and by the
     * tap when [open] is set.
     * False = nothing was put on the phone (quiet hours, or Android refused).
     */
    fun push(
        ctx: Context,
        title: String,
        body: String,
        alert: Boolean = false,
        buttons: List<Pair<String, String>> = emptyList(),
        ignoreQuiet: Boolean = false,
        actions: List<Notification.Action> = emptyList(),
        id: Int? = null,
        log: Boolean = true,
        open: String = "",
        goesAfterMs: Long = 0L,
        join: AttendanceMark.Ask? = null,
        openWith: Intent? = null,
    ): Boolean {
        val logTs = if (log) NotifyLog.add(ctx, "notif", title, body, buttons) else System.nanoTime()
        val nid = id ?: (logTs.hashCode() and 0x7fffffff)
        if (!ignoreQuiet && Checker.inQuiet(java.time.ZonedDateTime.now(zone()), Prefs(ctx))) {
            if (byHand.get() == true && log) hold(ctx, title, body, alert, buttons)
            return false
        }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        ensureChannels(nm)
        // no web address in what is read; the buttons below keep theirs
        val words = NotifyLog.shown(body).text
        val b = Notification.Builder(ctx, if (alert) CH_ALERT else CH_INFO)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle(NotifyLog.shown(title).text.take(100))
            .setContentText(words.lineSequence().firstOrNull() ?: "")
            .setStyle(Notification.BigTextStyle().bigText(words.take(3000)))
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(
                if (open.isEmpty()) openAppIntent(ctx, logTs) else PendingIntent.getActivity(
                    ctx, nid, openWith ?: Intent(Intent.ACTION_VIEW, Uri.parse(open)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        if (goesAfterMs > 0) b.setTimeoutAfter(goesAfterMs)
        actions.forEach { b.addAction(it) }
        for ((i, bt) in buttons.take(3 - actions.size).withIndex()) {
            if (bt.second.isEmpty()) continue
            val joining = join?.takeIf { bt.first == "Join class" }
            val intent = joining?.let { AttendanceMark.joinIntent(ctx, it, bt.second) }
                ?: openWith?.takeIf { bt.first == "Sign attendance" || bt.first == "Open Spectrum page" }
                ?: AppLink.intent(ctx, bt.second, (logTs.hashCode() and 0x7fffffff))
                ?: Intent(Intent.ACTION_VIEW, Uri.parse(bt.second)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val code = (logTs.hashCode() and 0x7fffffff) + i
            val pi = PendingIntent.getActivity(
                ctx, code, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            // nobody signs for you from the lock screen
            if (joining != null) b.addAction(AttendanceMark.action(bt.first, pi))
            else @Suppress("DEPRECATION") b.addAction(0, bt.first.take(30), pi)
        }
        return try {
            nm.notify(nid, b.build())
            true
        } catch (e: SecurityException) {
            false   // notification permission not granted
        }
    }

    /** True on the thread of a silent check in quiet hours (asked for, or "Keep checking at night"). */
    val byHand = ThreadLocal<Boolean>()

    private fun held(ctx: Context) = ctx.getSharedPreferences("held_notifications", Context.MODE_PRIVATE)

    /** Already in the Inbox; the pop-up it would have had on the first check after quiet hours is kept for then. */
    private fun hold(ctx: Context, title: String, body: String, alert: Boolean, buttons: List<Pair<String, String>>) {
        val all = org.json.JSONArray(held(ctx).getString("list", "[]"))
        all.put(org.json.JSONObject().put("t", title).put("b", body).put("a", alert).put("token", Prefs(ctx).token.hashCode())
            .put("u", org.json.JSONArray(buttons.map { org.json.JSONArray(listOf(it.first, it.second)) })))
        held(ctx).edit().putString("list", all.toString()).apply()
    }

    fun postHeld(ctx: Context) {
        val all = org.json.JSONArray(held(ctx).getString("list", "[]"))
        if (all.length() == 0) return
        held(ctx).edit().clear().apply()
        for (i in 0 until all.length()) {
            val o = all.getJSONObject(i)
            if (o.getInt("token") != Prefs(ctx).token.hashCode()) continue   // logged out or another account since
            val u = o.getJSONArray("u")
            push(ctx, o.getString("t"), o.getString("b"), o.getBoolean("a"),
                (0 until u.length()).map { u.getJSONArray(it).getString(0) to u.getJSONArray(it).getString(1) }, log = false)
        }
    }
}
