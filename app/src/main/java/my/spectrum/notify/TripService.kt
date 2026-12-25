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
 * live feed and updates; at "leave now", "the bus is 2 minutes away" and "get off at the next stop" it pops up with a
 * sound, once each. With location allowed it also follows where you are ([TripGps]), so the steps move on as you walk
 * and ride, with the screen off too; it stops reading the location, and itself, when the trip is over.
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
    private var lm: android.location.LocationManager? = null
    private var lastShown = 0L
    private val onLoc = object : android.location.LocationListener {
        override fun onLocationChanged(loc: android.location.Location) {
            // the network's guess is only used while GPS has nothing better
            val cur = TripGps.fix(this@TripService)
            if (loc.provider != android.location.LocationManager.GPS_PROVIDER && cur != null && cur.acc < loc.accuracy && System.currentTimeMillis() - cur.at < 30_000) return
            TripGps.save(this@TripService, TripGps.Fix(loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else 50f, System.currentTimeMillis()))
            // the notification at most every 5 seconds
            if (System.currentTimeMillis() - lastShown > 5_000) update()
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }

    private fun canLocate() = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission")
    private fun follow() {
        if (lm != null || !canLocate()) return
        val m = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        lm = m
        for ((p, ms, metres) in listOf(Triple(android.location.LocationManager.GPS_PROVIDER, 4_000L, 5f), Triple(android.location.LocationManager.NETWORK_PROVIDER, 10_000L, 15f))) {
            try { if (m.isProviderEnabled(p)) m.requestLocationUpdates(p, ms, metres, onLoc, Looper.getMainLooper()) } catch (_: Exception) { }
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            val live = TripTracker.needsLive(TripTracker.trip(this@TripService, Shuttle.data(this@TripService)))
            Thread {
                if (live) LiveBuses.refresh()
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
        // the walking paths, for "350 m walk" along them (read once, off the main thread)
        if (WalkRouter.loaded() == null) Thread { WalkRouter.graph(applicationContext) }.start()
        // the first time: pop up, so you see the trip has started
        val n = build(this, TripTracker.status(this, d, t), loud = true)
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or (if (canLocate()) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try { startForeground(ID, n, type) } catch (_: SecurityException) { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        } else startForeground(ID, n)
        follow()
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    private fun update() {
        val d = Shuttle.data(this)
        val t = TripTracker.trip(this, d)
        if (t == null) { stopSelf(); return }
        val s = TripTracker.status(this, d, t)
        lastShown = System.currentTimeMillis()
        if (s.done) {
            val arrived = s.alert == "arrived"
            stop(this); stopSelf()
            // arrived (seen from where you are): say so once, then the notification goes by itself
            if (arrived) getSystemService(NotificationManager::class.java).notify(ID + 1, Notification.Builder(this, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.lk_bus).setContentTitle(s.title).setContentText("Trip over.").setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000L).build())
            return
        }
        val loud = s.alert != null && TripTracker.firstTime(this, s.alert)
        getSystemService(NotificationManager::class.java).notify(ID, build(this, s, loud))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { lm?.removeUpdates(onLoc) } catch (_: Exception) { }
        lm = null
        super.onDestroy()
    }
}
