package my.spectrum.notify

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** R12: which links open in the in-app browser tab, and which keep opening their own app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LinkTabTest {
    @Test fun meetingLinksOpenTheirApp() = listOf(
        "https://teams.microsoft.com/l/meetup-join/19%3ameeting", "https://um-edu-my.zoom.us/j/123", "https://meet.google.com/abc-defg-hij",
        "https://teams.live.com/meet/123",
    ).forEach { assertTrue(it, isAppLink(it)) }

    @Test fun lecturersLinksOpenInTheTab() = listOf(
        "https://www.youtube.com/watch?v=abc", "https://drive.google.com/drive/folders/abc", "https://forms.gle/abc",
        "https://spectrum.um.edu.my/mod/assign/view.php?id=1", "https://notzoom.us.example.com/x",
    ).forEach { assertFalse(it, isAppLink(it)) }
}
