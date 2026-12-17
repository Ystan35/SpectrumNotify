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

    /** Grab's booking screen with the drop-off set; null without coordinates. */
    fun grabLink(lat: Double?, lng: Double?): String? {
        if (lat == null || lng == null) return null
        return "grab://open?screenType=BOOKING&dropOffLatitude=${num(lat)}&dropOffLongitude=${num(lng)}"
    }

    /** Bolt's ride booking with pickup at your location and the drop-off set; null without coordinates. */
    fun boltLink(lat: Double?, lng: Double?, title: String): String? {
        if (lat == null || lng == null) return null
        return "taxify://action/bookaride?pickup=my_location&dropoff_latitude=${num(lat)}&dropoff_longitude=${num(lng)}" +
            "&dropoff_title=" + Uri.encode(title)
    }

    fun openGrab(ctx: Context, to: ShuttleModel.Place) = open(ctx, GRAB, grabLink(to.lat, to.lng))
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
