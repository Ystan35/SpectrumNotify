package my.spectrum.notify

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Importing a settings file must not carry another phone's calendar row numbers, nor an events list the app cannot read. */
class SettingsBackupTest {
    private val ev = """{"id":7,"title":"Viva","note":"","date":"2026-12-10","start":600,"end":660,"repeat":"none","reminders":[0],"allDay":false,"color":-1,"endDate":"","calId":42}"""

    private fun file(events: String, settings: String = "") = JSONObject().put("app", "SpectrumNotify settings").put("prefs", JSONObject()
        .put("events", JSONObject().put("list", JSONObject().put("t", "s").put("v", events)))
        .put("settings", JSONObject(if (settings.isEmpty()) "{}" else settings))).toString()

    private fun list(plan: SettingsBackup.Plan) = JSONArray(plan.values.getValue("events").getValue("list") as String)

    @Test fun anotherPhonesCalendarIdIsDropped() {
        val e = list(SettingsBackup.read(file("[$ev]"))).getJSONObject(0)
        assertFalse(e.has("calId"))
        assertEquals("Viva", e.getString("title"))
    }

    @Test fun undoKeepsThisPhonesCalendarId() =
        assertEquals(42L, list(SettingsBackup.read(file("[$ev]"), keepCalendarLinks = true)).getJSONObject(0).getLong("calId"))

    @Test fun anEventsListTheAppCannotReadIsLeftOut() {
        for (bad in listOf("not json", "[1]", """[{"id":1,"date":"tomorrow"}]""", """[{"id":1}]""")) {
            val plan = SettingsBackup.read(file(bad))
            assertNull(bad, plan.values.getValue("events")["list"])
            assertEquals(bad, 1, plan.skipped)
        }
    }

    @Test fun calendarSwitchAndOrphansStayOnThePhone() {
        val plan = SettingsBackup.read(file("[]", """{"calendarSync":{"t":"b","v":true},"quietStart":{"t":"i","v":2}}"""))
        assertFalse(plan.values.getValue("settings").containsKey("calendarSync"))
        assertEquals(0, plan.skipped)   // not counted as an unsafe value either
    }

    @Test fun reimportOnTheSamePhoneKeepsItsLink() {
        val imported = list(SettingsBackup.read(file("[$ev]"))).toString()
        assertEquals(42L, JSONArray(SettingsBackup.relink(imported, "[$ev]")).getJSONObject(0).getLong("calId"))
        // an event this phone does not have stays unlinked
        assertTrue(JSONArray(SettingsBackup.relink(imported, "[]")).getJSONObject(0).let { !it.has("calId") })
        assertTrue(JSONArray(SettingsBackup.relink(imported, null)).getJSONObject(0).let { !it.has("calId") })
    }
}
