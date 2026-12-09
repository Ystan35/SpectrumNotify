package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text drawn on or in a calendar's colour stays readable; the app's own palette looks as before. */
class ContrastTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()
    private val banana = 0xFFF6BF26.toInt()   // Google Calendar "Banana"

    @Test fun ratioMatchesWcag() {
        assertEquals(21.0, contrast(white, black), 0.01)
        assertEquals(1.0, contrast(banana, banana), 0.001)
        assertTrue(contrast(white, banana) < 2.0)
    }

    @Test fun pickTheTextThatReadsOnAPaleFill() {
        assertEquals(black, readableOn(banana, white, black))
        assertEquals(white, readableOn(0xFF1B3F6B.toInt(), white, black))
        assertEquals(white, readableOn(0xFF777777.toInt(), white, white))
    }

    @Test fun paleTintAsTextFallsBack() {
        val bar = 0xFFF3F6FA.toInt()
        val dim = 0xFF4F5C6B.toInt()
        assertEquals(dim, tintText(banana, bar, dim))
        assertEquals(0xFF2F55E4.toInt(), tintText(0xFF2F55E4.toInt(), bar, dim))
    }

    // the theme's colours (Ui.palette): BG/onAccent and TEXT, normal and high contrast, dark then light
    private val darkBar = 0xFF162231.toInt(); private val darkBg = 0xFF0F1722.toInt()
    private val darkText = listOf(0xFFEAF1F8.toInt(), 0xFFFAFDFF.toInt())
    private val lightBar = 0xFFF3F6FA.toInt(); private val lightText = listOf(0xFF17212C.toInt(), 0xFF0B131B.toInt())
    private val darkTints = listOf(0xFF7A9BFF, 0xFF4ADE9A, 0xFFFFC857, 0xFFFF7A7A, 0xFFB794FF, 0xFF5CD6E6, 0xFFFFA45C, 0xFFF48FB1, 0xFFA3E635, 0xFF94A3B8,
        0xFFD4A5F7, 0xFFE2C0FA, 0xFF7CC4F5, 0xFFC4E6FD).map { it.toInt() }   // Timetable palette, PURPLE and CYAN (normal, high contrast)
    private val lightTints = listOf(0xFF2F55E4, 0xFF0E7553, 0xFF8A5E00, 0xFFC93636, 0xFF6B46C8, 0xFF0A7584, 0xFFA85008, 0xFFC2185B, 0xFF3F6E0B, 0xFF475569,
        0xFF8446AE, 0xFF6A2F92, 0xFF1B5FA8, 0xFF124A86).map { it.toInt() }

    @Test fun appColoursLookAsBefore() {
        for (t in darkTints) {
            for (text in darkText) assertEquals(darkBg, readableOn(t, darkBg, text))   // onTint keeps onAccent()
            assertEquals(t, tintText(t, darkBar, 0))
        }
        for (t in lightTints) {
            for (text in lightText) assertEquals(white, readableOn(t, white, text))
            assertEquals(t, tintText(t, lightBar, 0))
        }
    }
}
