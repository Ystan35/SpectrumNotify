package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** Phone-calendar events are read only and stay out of everything but the screens. */
class PhoneCalendarTest {
    private val kl = ZoneId.of("Asia/Kuala_Lumpur")
    private fun ms(date: String, h: Int, m: Int, z: ZoneId) = LocalDate.parse(date).atTime(h, m).atZone(z).toInstant().toEpochMilli()
    private fun utcMidnight(date: String) = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test fun timedSameDay() =
        assertEquals(listOf(PhoneCalendar.Piece(LocalDate.parse("2026-12-10"), null, 600, 660)),
            PhoneCalendar.pieces(ms("2026-12-10", 10, 0, kl), ms("2026-12-10", 11, 0, kl), false, kl))

    @Test fun timedCrossingMidnightSplitsPerDay() =
        assertEquals(listOf(PhoneCalendar.Piece(LocalDate.parse("2026-12-10"), null, 23 * 60, 1440), PhoneCalendar.Piece(LocalDate.parse("2026-12-11"), null, 0, 90)),
            PhoneCalendar.pieces(ms("2026-12-10", 23, 0, kl), ms("2026-12-11", 1, 30, kl), false, kl))

    @Test fun timedEndingAtMidnightHasNoEmptyPiece() =
        assertEquals(1, PhoneCalendar.pieces(ms("2026-12-10", 22, 0, kl), ms("2026-12-11", 0, 0, kl), false, kl).size)

    @Test fun allDayOneDayUsesTheUtcDate() =
        assertEquals(listOf(PhoneCalendar.Piece(LocalDate.parse("2026-12-10"), null, 0, 1440)),
            PhoneCalendar.pieces(utcMidnight("2026-12-10"), utcMidnight("2026-12-11"), true, kl))

    @Test fun allDayThreeDaysIsOnePieceWithAnEndDate() {
        val p = PhoneCalendar.pieces(utcMidnight("2026-12-10"), utcMidnight("2026-12-13"), true, kl).single()
        assertEquals(LocalDate.parse("2026-12-10"), p.date)
        assertEquals(LocalDate.parse("2026-12-12"), p.endDate)
    }

    @Test fun localDateNotUtcDateForTimedEvents() {
        // 00:30 on the 11th in Kuala Lumpur is still the 10th in UTC
        val p = PhoneCalendar.pieces(ms("2026-12-11", 0, 30, kl), ms("2026-12-11", 1, 0, kl), false, kl).single()
        assertEquals(LocalDate.parse("2026-12-11"), p.date)
        assertEquals(30, p.start)
    }

    private val accepted = android.provider.CalendarContract.Attendees.ATTENDEE_STATUS_ACCEPTED

    @Test fun ownSyncedCopiesAreNotShownTwice() {
        assertTrue(PhoneCalendar.shown(1, 10, null, accepted, setOf(1L), setOf(99L)))
        assertFalse(PhoneCalendar.shown(1, 99, null, accepted, setOf(1L), setOf(99L)))
        assertFalse(PhoneCalendar.shown(2, 10, null, accepted, setOf(1L), emptySet()))
    }

    @Test fun editedOccurrenceOfAnOwnCopyIsNotShown() {
        // Google Calendar's exception row: a new event id, ORIGINAL_ID = the app's copy
        assertFalse(PhoneCalendar.shown(1, 500, 99, accepted, setOf(1L), setOf(99L)))
        assertTrue(PhoneCalendar.shown(1, 500, 77, accepted, setOf(1L), setOf(99L)))
    }

    @Test fun declinedInvitesAreNotShown() {
        assertFalse(PhoneCalendar.shown(1, 10, null, android.provider.CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED, setOf(1L), emptySet()))
        assertTrue(PhoneCalendar.shown(1, 10, null, android.provider.CalendarContract.Attendees.ATTENDEE_STATUS_NONE, setOf(1L), emptySet()))
    }

    @Test fun colourFallsBackToTheCalendarsThenToNone() {
        assertEquals(0xFF112233.toInt(), PhoneCalendar.colorOf(0x112233, 0x445566))
        assertEquals(0xFF445566.toInt(), PhoneCalendar.colorOf(null, 0x445566))
        assertNull(PhoneCalendar.colorOf(null, null))  // never opaque black: the app accent is drawn instead
    }

    @Test fun listsShowOneRowPerOccurrence() {
        val ref = Events.PhoneRef(5, 1000, 2000, null)
        val p1 = Events.Event(-1, "Late", "", LocalDate.parse("2026-12-10"), 23 * 60, 1440, Events.REPEAT_NONE, emptyList(), phone = ref)
        val p2 = p1.copy(id = -2, date = LocalDate.parse("2026-12-11"), startTime = 0, endTime = 60)
        val next = p1.copy(id = -3, phone = ref.copy(beginMs = 90_000))   // the next occurrence of the same event
        val mine = Events.Event(7, "Mine", "", LocalDate.parse("2026-12-10"), 600, 660, Events.REPEAT_NONE, emptyList())
        assertEquals(listOf(p1, next, mine), PhoneCalendar.firstPieces(listOf(p1, p2, next, mine)))
    }

    private fun phoneEvent() = Events.Event(-1, "Lecture", "", LocalDate.parse("2026-12-10"), 600, 660, Events.REPEAT_NONE, emptyList(), phone = Events.PhoneRef(5, 0, 1, 0xFF112233.toInt()))

    @Test fun phoneEventTintIsItsCalendarColour() = assertEquals(0xFF112233.toInt(), phoneEvent().tint())

    @Test fun savingAPhoneEventIsRefused() {
        // returns before touching the context; a real use of it would fail here
        val ctx = Class.forName("sun.misc.Unsafe").let { u ->
            val inst = u.getDeclaredField("theUnsafe").also { it.isAccessible = true }.get(null)
            u.getMethod("allocateInstance", Class::class.java).invoke(inst, android.content.ContextWrapper::class.java) as android.content.Context
        }
        Events.save(ctx, phoneEvent())
    }

    @Test fun backupKeepsThePhoneCalendarChoiceOnThePhone() {
        val file = org.json.JSONObject().put("app", "SpectrumNotify settings").put("prefs", org.json.JSONObject()
            .put("settings", org.json.JSONObject("""{"phoneCalendarOn":{"t":"b","v":true},"phoneCalendars":{"t":"set","v":["1"]}}"""))).toString()
        val plan = SettingsBackup.read(file)
        assertNull(plan.values["settings"]?.get("phoneCalendarOn"))
        assertNull(plan.values["settings"]?.get("phoneCalendars"))
    }

    @Test fun nothingThatTalksToTheAiOrSchedulesRemindersReadsThePhoneCalendar() {
        for (f in listOf("Assistant", "AiTools", "Ai", "Scheduler", "CalendarSync", "SettingsBackup", "Widgets", "MorningSummary")) {
            val file = File("src/main/java/my/spectrum/notify/$f.kt")
            if (file.exists()) assertFalse("$f reads PhoneCalendar", file.readText().contains("PhoneCalendar"))
        }
    }
}
