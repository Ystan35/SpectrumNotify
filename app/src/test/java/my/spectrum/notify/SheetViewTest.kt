package my.spectrum.notify

import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The sheet view does its work once, however often it is drawn. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SheetViewTest {
    private fun view(merges: List<IntArray>): SheetView {
        val cells = HashMap<Long, Sheets.Cell>()
        for (r in 0 until 500) for (c in 0 until 20) cells[Sheets.key(r, c)] = Sheets.Cell("made up $r $c")
        val grid = Sheets.Grid("Made up", FloatArray(20) { 60f }, FloatArray(500) { 15f }, cells, merges, 1, 1)
        return SheetView(RuntimeEnvironment.getApplication(), grid).apply { layout(0, 0, 600, 800) }
    }

    @Test fun cellsInViewAreLaidOutOnceNotOnEveryFrame() {
        val v = view(emptyList())
        val c = Canvas(Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888))
        v.draw(c)
        val first = v.layoutsBuilt
        assertTrue("only the cells in view: $first", first in 1..400)
        repeat(5) { v.draw(c) }
        assertEquals(first, v.layoutsBuilt)
    }

    @Test fun aMergeOfWholeColumnsIsNotHeldCellByCell() {
        val v = view(listOf(intArrayOf(0, 2, 1_048_575, 5), intArrayOf(3, 18, 3, 40)))
        assertEquals(501, v.mergeEntries)
        v.draw(Canvas(Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)))
    }
}
