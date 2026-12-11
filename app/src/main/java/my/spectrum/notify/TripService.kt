package my.spectrum.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Keeps a started trip on the screen as a notification that stays until you arrive (or tap End trip): the next bus
 * with a countdown (live where Rapid KL reports it), when to leave, and what comes next. Every 30 seconds it reads the
 * live feed and updates; at "leave now", "the bus is 2 minutes away" and "get off soon" it pops up with a sound, once
 * each. It stops itself when the trip is over.
 */
class TripService : Service() {
    companion object {
        const val CHANNEL = "trip"
        const val CHANNEL_ALERT = "trip_alerts"
        const val ID = 4711
        const val ACTION_END = "my.spectrum.notify.END_TRIP"

        fun start(ctx: Context) {
            val i = Intent(ctx, TripService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            TripTracker.end(ctx)
            ctx.stopService(Intent(ctx, TripService::class.java))
            ctx.getSystemService(NotificationManager::class.java).cancel(ID)
        }

        private fun channels(nm: NotificationManager) {
            // the trip itself: quiet updates; the moments that matter: a sound and a pop-up
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Trip in progress", NotificationManager.IMPORTANCE_LOW).apply {
                description = "The bus you are waiting for, while a trip runs"
            })
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, "Trip alerts: leave now, bus coming, get off", NotificationManager.IMPORTANCE_HIGH))
        }

        /** The notification for [s]: countdown, End trip and Open map. [loud] pops it up with a sound. */
        fun build(ctx: Context, s: TripTracker.Status, loud: Boolean): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            channels(nm)
            val open = PendingIntent.getActivity(ctx, 1, Intent(ctx, TripActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val end = PendingIntent.getService(ctx, 2, Intent(ctx, TripService::class.java).setAction(ACTION_END),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val b = Notification.Builder(ctx, if (loud) CHANNEL_ALERT else CHANNEL)
                .setSmallIcon(R.drawable.lk_bus)
                .setContentTitle(s.title)
                .setContentText(s.text)
                .setStyle(Notification.BigTextStyle().bigText(s.text))
                .setOngoing(true)
                .setOnlyAlertOnce(!loud)
                .setCategory(Notification.CATEGORY_NAVIGATION)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, "Open map", open).build())
                .addAction(Notification.Action.Builder(null, "End trip", end).build())
            // a countdown that runs by itself between updates
            if (s.countdownTo != null && s.countdownTo > System.currentTimeMillis()) {
                b.setWhen(s.countdownTo).setShowWhen(true).setUsesChronometer(true)
                if (android.os.Build.VERSION.SDK_INT >= 24) b.setChronometerCountDown(true)
            }
            return b.build()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            Thread {
                LiveBuses.refresh()
                handler.post { update() }
            }.start()
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_END) { stop(this); stopSelf(); return START_NOT_STICKY }
        val d = Shuttle.data(this)
        val t = TripTracker.trip(this, d)
        if (t == null) { stopSelf(); return START_NOT_STICKY }
        // the first time: pop up, so you see the trip has started
        val n = build(this, TripTracker.status(this, d, t), loud = true)
        if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    private fun update() {
        val d = Shuttle.data(this)
        val t = TripTracker.trip(this, d)
        if (t == null) { stopSelf(); return }
        val s = TripTracker.status(this, d, t)
        if (s.done) { stop(this); stopSelf(); return }
        val loud = s.alert != null && TripTracker.firstTime(this, s.alert)
        getSystemService(NotificationManager::class.java).notify(ID, build(this, s, loud))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
