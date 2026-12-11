package my.spectrum.notify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket SN-VFE7X (#34): "where is fop if conducted as physical classes" while the course is set online. */
class OliInPersonRoomTest : AppFixture() {
    private val asked = "Where is the location of WIX1003 classes if conducted as physical classes?"

    @Test fun theTicketSentenceAsksForTheInPersonRoom() {
        assertTrue(Assistant.asksInPersonRoom(asked))
        assertTrue(Assistant.asksInPersonRoom("which room is wix1003 when it's face to face"))
        assertFalse(Assistant.asksInPersonRoom("where is my next class"))
        assertFalse(Assistant.asksInPersonRoom("is wix1003 physical this week"))
    }

    @Test fun anOnlineCourseStillGivesItsRoomInPerson() {
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60, room = "MM4")
        session("WIX1003", 12 * 60, 60)
        Timetable.setCourseMode(ctx, "WIX1003", "online")
        val r = Assistant.answer(ctx, asked)
        assertTrue(r.text, "online this time" in r.text && "in person, it is in MM4" in r.text)
    }

    @Test fun anInPersonCourseGivesItsRoom() {
        umClass("WIX1003", SlotKind.TUTORIAL, 12 * 60, 13 * 60, room = "MM4")
        session("WIX1003", 12 * 60, 60)
        val r = Assistant.answer(ctx, asked)
        assertTrue(r.text, "MM4" in r.text)
    }
}
