package my.spectrum.notify

import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

/**
 * The rules every class alert keeps, run through the alerts the background check sends (Alerts.sendDue). Each one
 * broke before: alerts for another Occ (SN-J6ACW), a class you removed still alerting, the start alert cancelled
 * (0.29), repeats from a check that ran twice, pop-ups in quiet hours.
 */
class NotificationRulesTest : AppFixture() {

    private fun shown() = shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications.size

    @Test fun eachAlertComesOnce() {
        session("WIA2001", 12 * 60, 60)
        assertTrue(text(sendAt(at(11, 55))).contains("Upcoming class in ~5 min"))
        // the check runs every 10 minutes and the alarm fires too: the same class must not alert again
        assertFalse(text(sendAt(at(11, 57))).contains("Upcoming class"))
        assertEquals(1, sendAt(at(12, 1)).count { it.title.contains("has started") })
        assertTrue(sendAt(at(12, 3)).none { it.title.contains("has started") })
    }

    @Test fun theUpcomingClassNoticeGoesWhenTheClassStarts() {
        session("WIA2001", 12 * 60, 60)
        fun posted(title: String) = shadowOf(ctx.getSystemService(NotificationManager::class.java)).allNotifications
            .single { it.extras.getCharSequence("android.title").toString().startsWith(title) }
        sendAt(at(11, 54))
        assertEquals(6 * 60_000L, posted("Upcoming class in ~6 min").timeoutAfter)
        sendAt(at(12, 1))
        assertEquals("the attendance reminder stays", 0L, posted("WIA2001 has started").timeoutAfter)
    }

    @Test fun theLinkButtonsAreNamedPlainly() {
        session("WIA2001", 12 * 60, 60).put("description", "https://um.zoom.us/j/111 or https://meet.google.com/abc-defg-hij")
        saveCalendar()
        val notice = sendAt(at(11, 55)).single { it.title.startsWith("Upcoming class") }
        assertEquals(listOf("Join class", "Link 2"), notice.buttons.map { it.first })
    }

    @Test fun lastChanceComesBeforeTheEnd() {
        session("WIA2001", 12 * 60, 60)
        val n = text(sendAt(at(12, 50)))
        assertTrue(n, n.contains("signed your attendance?") && n.contains("Class ends at 13:00"))
    }

    @Test fun nothingAfterTheClassHasEnded() {
        session("WIA2001", 12 * 60, 60)
        assertTrue(text(sendAt(at(13, 5))).let { !it.contains("Upcoming class") && !it.contains("attendance") })
    }

    @Test fun anotherOccsSessionSendsNothingAndIsNotShown() {
        // SN-J6ACW: your Occ is 6; Spectrum also lists Occ 13 and 15's session
        Prefs(ctx).myGroups = "WIA2001:occ6"
        session("WIA2001", 12 * 60, 60, name = "Attendance OCC13, 15 - Lecture")
        assertTrue(Checker.classItems(ctx, State(ctx), Prefs(ctx)).isEmpty())
        // nor on the Timetable: learned from, it was alerted as a class Spectrum does not list
        assertTrue(Timetable.on(Timetable.all(ctx, null), day).isEmpty())
        // no alert, and the morning summary does not list it either
        assertFalse(text(sendAt(at(11, 55))).contains("WIA2001"))
        assertFalse(text(sendAt(at(12, 1))).contains("WIA2001"))
    }

    @Test fun yourOwnOccsSessionStillAlerts() {
        Prefs(ctx).myGroups = "WIA2001:occ6"
        session("WIA2001", 12 * 60, 60, name = "Attendance (Lecture: OCC 4, 5, 6, 9)")
        assertTrue(text(sendAt(at(11, 55))).contains("Upcoming class"))
    }

    @Test fun aClassYouRemovedIsSilent() {
        val e = session("WIA2001", 12 * 60, 60)
        Timetable.hide(ctx, Timetable.slotKeyOf(e)!!)
        assertTrue(Checker.classItems(ctx, State(ctx), Prefs(ctx)).isEmpty())
        // no alert, and the morning summary does not list it either
        assertFalse(text(sendAt(at(11, 55))).contains("WIA2001"))
        assertFalse(text(sendAt(at(12, 1))).contains("WIA2001"))
    }

    @Test fun noSignAlertWhenTheLecturerTakesAttendance() {
        session("WIA2001", 12 * 60, 60)
        Timetable.setAttMode(ctx, "WIA2001", "manual")
        assertTrue(sendAt(at(12, 1)).none { it.title.contains("sign your attendance") })
    }

    @Test fun startAlertsOffInSettingsMeansNone() {
        session("WIA2001", 12 * 60, 60)
        Prefs(ctx).attStartAlert = false
        assertTrue(sendAt(at(12, 1)).none { it.title.contains("has started") })
    }

    @Test fun aUmClassSpectrumDoesNotListStillGetsItsAlerts() {
        // some lecturers never add an attendance entry: your timetable's class still gets the start alert
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60)
        val n = text(sendAt(at(12, 1)))
        assertTrue(n, n.contains("WIX1003") && n.contains("Started 12:00"))
    }

    @Test fun quietHoursKeepTheAlertInTheListButSilent() {
        // quiet hours follow the real clock: make the hour around now quiet
        val h = java.time.ZonedDateTime.now(zone()).hour
        Prefs(ctx).quietStart = h; Prefs(ctx).quietEnd = (h + 2) % 24
        session("WIA2001", 12 * 60, 60)
        assertTrue("still in the bell list", text(sendAt(at(11, 55))).contains("Upcoming class"))
        assertEquals("no pop-up", 0, shown())
    }

    @Test fun outsideQuietHoursTheAlertPopsUp() {
        session("WIA2001", 12 * 60, 60)
        sendAt(at(11, 55))
        assertTrue(shown() >= 1)
    }
}
