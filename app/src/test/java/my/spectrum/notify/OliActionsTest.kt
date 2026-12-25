package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Oli reads out of "do this for me" sentences, and what it must leave as plain questions. */
class OliActionsTest {
    @Test fun teamsLinkIsAMeetingLink() {
        val a = OliActions.linkAsk("use this link for wix1003 tutorials https://teams.microsoft.com/l/meetup-join/abc123")!!
        assertEquals(OliActions.LinkKind.MEETING, a.kind)
        assertEquals("https://teams.microsoft.com/l/meetup-join/abc123", a.url)
    }

    @Test fun attendancePageIsRecognised() =
        assertEquals(OliActions.LinkKind.ATTENDANCE,
            OliActions.linkAsk("set https://spectrum.um.edu.my/mod/attendance/view.php?id=1127746 as the attendance for cso")!!.kind)

    @Test fun otherLinkIsUnknownSoOliAsks() =
        assertEquals(OliActions.LinkKind.UNKNOWN, OliActions.linkAsk("save https://example.com/room for fop")!!.kind)

    @Test fun trailingPunctuationIsNotPartOfTheLink() =
        assertEquals("https://meet.google.com/abc-defg-hij", OliActions.linkAsk("use https://meet.google.com/abc-defg-hij.")!!.url)

    @Test fun aQuestionAboutALinkChangesNothing() = assertNull(OliActions.linkAsk("give me the maya link"))
    @Test fun aLinkWithoutAChangeWordChangesNothing() = assertNull(OliActions.linkAsk("is https://teams.microsoft.com/l/meetup-join/abc ok"))

    @Test fun occIsRead() = assertEquals("2", OliActions.occAsk("set my occ for gig1017 to occ 2"))
    @Test fun occWithoutSpaceAndLetter() = assertEquals("6a", OliActions.occAsk("I'm in occ6a for wix1003"))
    @Test fun aQuestionAboutAnOccChangesNothing() = assertNull(OliActions.occAsk("which classes are in occ 2"))
    @Test fun noOccNumberIsNull() = assertNull(OliActions.occAsk("set my occ"))
    @Test fun numberAfterToIsRead() = assertEquals("2", OliActions.occAsk("set my occ for gig1017 to 2"))
    @Test fun numberAfterToWithOccWord() = assertEquals("12a", OliActions.occAsk("change my occ for wix1003 to occ 12a."))
    @Test fun aNumberWithoutTheOccWordIsNotAnOcc() = assertNull(OliActions.occAsk("set my reminder for gig1017 to 2"))

    @Test fun plainHttpIsNotAccepted() = assertNull(OliActions.linkAsk("use http://example.com/room for fop"))
    @Test fun aQuestionWithALinkChangesNothing() = assertNull(OliActions.linkAsk("can I use https://spectrum.um.edu.my on my laptop?"))
    @Test fun aQuestionAboutAnOccChangesNothing2() = assertNull(OliActions.occAsk("should I change from occ 1 to occ 2 for gig1017"))
    @Test fun whereQuestionWithOccIsNotARequest() = assertNull(OliActions.occAsk("i'm in occ 3, where is my tutorial?"))
    @Test fun modeChangeIsNotAnOccChange() = assertNull(OliActions.occAsk("set gig1017 occ 2 tutorial to online"))
    @Test fun myOccAloneIsNotAVerb() = assertNull(OliActions.occAsk("my occ 2 tutorial is when"))
    @Test fun urlsAreRemovedBeforeReadingTheCourse() = assertEquals("use   for cso", OliActions.withoutUrls("use https://zoom.us/j/abc for cso"))

    @Test fun addingToTheListIsReadBothWaysRound() {
        assertEquals("buy calculator", OliActions.todoAdd("add buy calculator to my list"))
        assertEquals("Buy Calculator", OliActions.todoAdd("Please put Buy Calculator on my to-do list."))
        assertEquals("email Dr Lim", OliActions.todoAdd("add email Dr Lim to the todo list please"))
        assertEquals("go to the bank", OliActions.todoAdd("add to my list: go to the bank"))
        assertEquals("print notes", OliActions.todoAdd("can you add print notes to my list?"))
    }

    @Test fun otherSentencesAddNothing() = listOf(
        "add an event tomorrow 9am gym", "add https://zoom.us/j/abc for cso", "did you add it to my list?", "add to my list",
        "add to my to-do list", "add to my list please", "add to my list pls", "add this to my list", "put that on my list",
        "add it to my list please",
    ).forEach { assertNull(it, OliActions.todoAdd(it)) }

    @Test fun askingForTheList() = listOf(
        "what's left today?", "whats left", "what is left to do today", "what's on my to-do list", "show me my list", "my todo list",
        "to do", "what do I still have to do today?", "what’s left?",
    ).forEach { assertTrue(it, OliActions.todoList(it)) }

    @Test fun classQuestionsAreNotTheList() = listOf(
        "how many classes left today", "what classes are left today", "what's left of the semester", "show my timetable", "what do I have today",
    ).forEach { assertFalse(it, OliActions.todoList(it)) }

    @Test fun sayingSomethingIsDone() {
        assertEquals("the lab report", OliActions.todoDone("done with the lab report"))
        assertEquals("the lab report", OliActions.todoDone("I've finished the lab report!"))
        assertEquals("quiz 2", OliActions.todoDone("mark quiz 2 as done"))
        assertEquals("pay fees", OliActions.todoDone("tick off pay fees"))
        assertNull(OliActions.todoDone("done with classes today?"))
        assertNull(OliActions.todoDone("when will I be done with class"))
    }

    @Test fun everyWordMustBeInTheTask() {
        assertTrue(OliActions.namesTask("the lab report", "Lab Report 2"))
        assertTrue(OliActions.namesTask("calc", "buy calculator"))
        assertFalse(OliActions.namesTask("quiz 2", "Quiz 1"))
        assertFalse(OliActions.namesTask("lab report", "lab manual"))
        assertFalse(OliActions.namesTask("it", "it"))
    }
}
