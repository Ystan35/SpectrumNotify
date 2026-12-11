package my.spectrum.notify

import org.junit.Assert.assertTrue
import org.junit.Test

/** The UI review's contrast fixes keep measuring 4.5:1 or more (A1, A2, A6). */
class ContrastFixesTest {
    private val white = 0xFFFFFFFF.toInt()

    // A1: white text on the hero's light gradient stop, and on the "Ends in" chip (a dark fill over that stop)
    @Test fun heroTextReads() = assertTrue(contrast(white, Ui.HERO_A) >= 4.5)
    @Test fun heroChipReads() = assertTrue(contrast(white, blend(0xFF000000.toInt(), Ui.HERO_A, 0x38)) >= 4.5)
    @Test fun heroSoftTextReads() = assertTrue(contrast(blend(white, Ui.HERO_A, 0xD9), Ui.HERO_A) >= 4.5)

    // A2: "Due in" chip text in light mode, for each urgency colour, on its own tinted fill
    @Test fun dueChipsRead() {
        val bar = 0xFFF3F6FA.toInt()
        for (col in listOf(0xFFB04747.toInt(), 0xFF985417.toInt(), 0xFF2B7757.toInt(), 0xFF85600C.toInt(), 0xFF1B5FA8.toInt())) {
            val fill = blend(col, bar, 0x26)
            assertTrue(Integer.toHexString(col), contrast(darkerFor(col, fill), fill) >= 4.5)
        }
    }

    // A6: every route colour in bus.json gets a badge ink that reads 4.5:1
    @Test fun routeBadgesRead() {
        val f = listOf("src/main/assets/bus.json", "app/src/main/assets/bus.json").map { java.io.File(it) }.first { it.exists() }
        val colours = Regex("\"color\":\\s*\"#([0-9A-Fa-f]{6})\"").findAll(f.readText()).map { (0xFF000000 or it.groupValues[1].toLong(16)).toInt() }.toSet()
        assertTrue(colours.size >= 5)
        for (c in colours) assertTrue(Integer.toHexString(c), contrast(routeInk(c), c) >= 4.5)
    }
}
