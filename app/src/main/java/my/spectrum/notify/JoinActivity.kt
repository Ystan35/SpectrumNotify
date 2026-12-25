package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/**
 * Join class from a notification or the widget, for a class that can be signed: opens the meeting, then counts the tap
 * ([AttendanceMark.joined]). No screen; not exported.
 */
class JoinActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(intent.getStringExtra(EXTRA_URL).orEmpty()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            Toast.makeText(applicationContext, "Cannot open link", Toast.LENGTH_SHORT).show()
        }
        if (saved == null) AttendanceMark.joined(this) { AttendanceMark.from(intent) }
        finish()
    }

    companion object {
        const val EXTRA_URL = "url"
    }
}
