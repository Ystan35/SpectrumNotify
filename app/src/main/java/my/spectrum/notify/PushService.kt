package my.spectrum.notify

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZonedDateTime

/**
 * Receives FCM pushes from the cloud poller and shows them as normal app
 * notifications (same channel, same log, quiet hours respected). No-op unless
 * the user enabled cloud push in Settings.
 */
class PushService : FirebaseMessagingService() {

    override fun onMessageReceived(msg: RemoteMessage) = Guard.step(this, "push") { receive(msg) }

    private fun receive(msg: RemoteMessage) {
        val p = Prefs(this)
        if (!p.cloudPush) return
        val now = ZonedDateTime.now(zone())
        val title = msg.notification?.title ?: msg.data["title"] ?: "Spectrum"
        val body = msg.notification?.body ?: msg.data["body"] ?: ""
        if (Checker.inQuiet(now, p)) {
            // still log it so it shows in the app's notification list
            NotifyLog.add(this, "notif", title, body, emptyList())
            return
        }
        Notifier.push(this, title, body)
    }

    override fun onNewToken(token: String) {
        // the Worker that registered this id was discontinued in v0.23.1: it is only kept
        Prefs(this).fcmToken = token
    }
}