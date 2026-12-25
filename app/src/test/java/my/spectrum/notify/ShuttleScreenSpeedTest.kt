package my.spectrum.notify

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.views.overlay.Marker
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The map is drawn with shared marks and only when it changes; a timed redraw does not take the field you type in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ShuttleScreenSpeedTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test fun theMapSharesItsMarksAndKeepsThemWhenNothingChanged() {
        val d = Shuttle.data(ctx)
        val map = ShuttleMap(ctx) { }
        val route = d.routes.first { it.isUm }
        map.show(d, route, null, null, null)
        val marks = map.view.overlays.filterIsInstance<Marker>()
        assertTrue(marks.size > 500)
        val icons = java.util.IdentityHashMap<Any, Boolean>()
        marks.forEach { icons[it.icon] = true }
        assertTrue("${icons.size} pictures", icons.size <= 8)
        map.show(d, route, null, null, null)
        assertSame(marks.first(), map.view.overlays.filterIsInstance<Marker>().first())
        map.show(d, route, null, d.places.getValue("UMC"), null)
        assertNotSame(marks.first(), map.view.overlays.filterIsInstance<Marker>().first())
        map.onDestroy()
    }

    private fun fields(v: View): List<EditText> = when (v) {
        is EditText -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { fields(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun aTimedRedrawWaitsWhileYouType() {
        Shuttle.setEnabled(ctx, true)
        val screen = Robolectric.buildActivity(ShuttleActivity::class.java).setup().get()
        val main = shadowOf(android.os.Looper.getMainLooper())
        main.idle()
        val root = screen.window.decorView
        val field = fields(root).first()
        assertTrue(field.requestFocus())
        main.idleFor(Duration.ofSeconds(61))
        assertSame(field, fields(root).first())
        assertEquals(field, screen.window.currentFocus)
        // leaving the field: the redraw that was held back happens now
        field.clearFocus()
        main.idle()
        assertNotSame(field, fields(root).first())
    }
}
