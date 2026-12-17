package my.spectrum.notify

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * "Open Grab" and "Open Bolt" under a train trip's steps: the app opens with the destination filled in and pickup at
 * where you are. No fares (neither app has a fare feed open to us).
 *
 * The two links are not documented by Grab or Bolt (they come from other people's code, tried on iPhone), so an
 * app update can break them: then the button just opens the app. Not installed: its Play Store page. Check on an
 * Android phone with each app before release. The package names are also in AndroidManifest's <queries>.
 */
object RideHailLinks {
    const val GRAB = "com.grabtaxi.passenger"
    const val BOLT = "ee.mtakso.client"

    private fun num(x: Double) = String.format(java.util.Locale.ROOT, "%.6f", x)

    /**
     * Grab's booking screen with the drop-off (and the pickup, when the phone knows where you are); null without
     * coordinates. A tester found Grab filled in neither end with the drop-off coordinates alone, so the names and the
     * pickup go along too, and [openGrab] also copies the destination so it can be pasted into Grab's "Where to?".
     */
    fun grabLink(lat: Double?, lng: Double?, title: String = "", from: Pair<Double, Double>? = null): String? {
        if (lat == null || lng == null) return null
        val pick = from?.let { (a, b) -> "&pickUpLatitude=${num(a)}&pickUpLongitude=${num(b)}" } ?: ""
        val name = if (title.isEmpty()) "" else "&dropOffName=" + Uri.encode(title) + "&dropOffAddress=" + Uri.encode(title)
        return "grab://open?screenType=BOOKING&taxiTypeId=0$pick&dropOffLatitude=${num(lat)}&dropOffLongitude=${num(lng)}$name"
    }

    /** Where the phone last was (within 10 min), without asking for anything; null when unknown or not allowed. */
    private fun lastHere(ctx: Context): Pair<Double, Double>? {
        val ok = android.content.pm.PackageManager.PERMISSION_GRANTED
        if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != ok &&
            ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != ok) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        return listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
            .mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Exception) { null } }
            .filter { System.currentTimeMillis() - it.time < 10 * 60_000 }
            .minByOrNull { it.accuracy }?.let { it.latitude to it.longitude }
    }

    /** Bolt's ride booking with pickup at your location and the drop-off set; null without coordinates. */
    fun boltLink(lat: Double?, lng: Double?, title: String): String? {
        if (lat == null || lng == null) return null
        return "taxify://action/bookaride?pickup=my_location&dropoff_latitude=${num(lat)}&dropoff_longitude=${num(lng)}" +
            "&dropoff_title=" + Uri.encode(title)
    }

    fun openGrab(ctx: Context, to: ShuttleModel.Place) {
        // Grab may ignore the link's places: the destination is on the clipboard to paste
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(android.content.ClipData.newPlainText("Destination", to.name))
        android.widget.Toast.makeText(ctx, "Copied \"${to.name}\". If Grab doesn't fill it in, paste it in Where to?", android.widget.Toast.LENGTH_LONG).show()
        open(ctx, GRAB, grabLink(to.lat, to.lng, to.name, lastHere(ctx)))
    }
    fun openBolt(ctx: Context, to: ShuttleModel.Place) = open(ctx, BOLT, boltLink(to.lat, to.lng, to.name))

    /** The link in the app; else the app itself; else its Play Store page. */
    private fun open(ctx: Context, pkg: String, link: String?) {
        val pm = ctx.packageManager
        val launch = pm.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            if (link != null) {
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                } catch (_: ActivityNotFoundException) {
                } catch (_: SecurityException) {
                }
            }
            try { ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
            }
        }
    }
}
