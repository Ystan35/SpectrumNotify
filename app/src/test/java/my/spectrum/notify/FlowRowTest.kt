package my.spectrum.notify

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Q5: Oli's reply buttons sit side by side and wrap only when they don't fit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FlowRowTest {
    /** A child as wide as a button with its text: [w] × 40. */
    private fun box(w: Int) = object : View(RuntimeEnvironment.getApplication()) {
        override fun onMeasure(ws: Int, hs: Int) = setMeasuredDimension(minOf(w, MeasureSpec.getSize(ws)), 40)
    }

    private fun laidOut(width: Int, vararg widths: Int): FlowRow {
        val row = FlowRow(RuntimeEnvironment.getApplication(), 10)
        widths.forEach { row.addView(box(it)) }
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, width, row.measuredHeight)
        return row
    }

    @Test fun sideBySideWhenTheyFit() {
        val r = laidOut(300, 100, 100)
        assertEquals(0, r.getChildAt(1).top); assertEquals(110, r.getChildAt(1).left); assertEquals(40, r.measuredHeight)
    }

    @Test fun wrapsWhenTheyDoNot() {
        val r = laidOut(300, 150, 150)
        assertEquals(0, r.getChildAt(1).left); assertEquals(50, r.getChildAt(1).top); assertEquals(90, r.measuredHeight)
    }
}
