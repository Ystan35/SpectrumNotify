package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class ClassDateTest {
    private val thu = LocalDate.of(2026, 12, 24)
    private fun date(hour: Int, tapped: LocalDate? = null, oneOff: LocalDate? = null, minute: Int = 0) =
        Timetable.classDate(4, oneOff, 14 * 60, tapped, thu.atTime(hour, minute))

    @Test fun theClassPopupIsAboutOneDate() {
        assertEquals("the day tapped, even after today's class", thu.plusWeeks(1), date(21, tapped = thu.plusWeeks(1)))
        assertEquals("still running", thu, date(13))
        assertEquals("ended, late signing still open", thu, date(15))
        assertEquals("the late hour is over", thu.plusWeeks(1), date(15, minute = 1))
        assertEquals("a one-off keeps its own", thu, date(21, oneOff = thu))
    }
}
