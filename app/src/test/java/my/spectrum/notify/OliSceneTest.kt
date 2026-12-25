package my.spectrum.notify

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The theme's scene behind Oli's chat, in the small window and the full chat. */
@Config(qualifiers = "w400dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OliSceneTest : AppFixture() {
    @After fun back() {
        Ui.use(false, false, "")
        OliChat.history.clear()
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    private fun idle() = shadowOf(android.os.Looper.getMainLooper()).idle()

    private fun look(theme: String, dark: Boolean, hc: Boolean = false) {
        val p = Prefs(ctx)
        p.themeMode = if (dark) 2 else 1
        p.highContrast = hc
        p.paletteId = theme
        Ui.use(dark, hc, theme)
    }

    /** A chat with one question and its answer, so bubbles and the icon row show. */
    private fun talk() {
        OliChat.history.clear()
        OliChat.add(OliChat.Msg(true, "What's due today?"))
        OliChat.add(OliChat.Msg(false, "1 due today\nLab report 3, 23:59", "Spectrum", Assistant.Reply("1 due today\nLab report 3, 23:59", source = "Spectrum"), "What's due today?"))
    }

    private fun card(): Pair<Activity, FrameLayout> {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        Ui.setup(a)
        val root = FrameLayout(a)
        root.setBackgroundColor(Ui.BG)
        a.setContentView(root)
        talk()
        FloatingOli.openSheet(a, root)
        idle()
        return a to root
    }

    private fun chat(): View {
        talk()
        val a = Robolectric.buildActivity(AssistantActivity::class.java, Intent()).setup().get()
        idle()
        return a.findViewById(android.R.id.content)
    }

    private fun places() = listOf("card" to card().second as View, "chat" to chat())

    private fun scene(v: View): OliSceneView? = v.findViewWithTag("oliScene")

    private fun shot(v: View, name: String, wide: Int = 800, high: Int = 1500) {
        v.measure(View.MeasureSpec.makeMeasureSpec(wide, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(high, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, wide, high)
        idle()
        v.measure(View.MeasureSpec.makeMeasureSpec(wide, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(high, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, wide, high)
        val dir = System.getenv("OLI_SHOTS") ?: return
        val b = Bitmap.createBitmap(wide, high, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun everyThemeHasTheSceneInBothPlacesByDayAndNight() {
        for (set in Palettes.all) for (dark in listOf(false, true)) {
            look(set.id, dark)
            for ((where, v) in places()) {
                val s = scene(v)
                assertNotNull("${set.id} $where", s)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, s!!.importantForAccessibility)
                shot(v, "$where-${set.id}-${if (dark) "dark" else "light"}")
                assertTrue("${set.id} $where", s.height > 800)
            }
        }
    }

    @Config(qualifiers = "w900dp-h1200dp-xhdpi")
    @Test fun itFillsATabletAtLargeText() {
        look("harbour", false)
        Prefs(ctx).textScale = 2
        for ((where, v) in places()) {
            shot(v, "tablet-large-$where", 1800, 2400)
            assertTrue(where, scene(v)!!.width > 1600)
        }
    }

    @Test fun plainWithHighContrastOrSwitchedOff() {
        look("harbour", false, hc = true)
        for ((where, v) in places()) assertNull(where, scene(v))
        look("harbour", false)
        OliScene.setPlain(ctx, true)
        assertTrue(OliScene.plain(ctx))
        for ((where, v) in places()) assertNull(where, scene(v))
        OliScene.setPlain(ctx, false)
    }

    private fun draws(s: OliSceneView): Boolean {
        s.draw(Canvas(Bitmap.createBitmap(s.width, s.height, Bitmap.Config.ARGB_8888)))
        return s.scheduled
    }

    @Test fun itMovesWhileShownAndStopsWhenClosed() {
        look("harbour", false)
        val (a, root) = card()
        shot(root, "moving")
        val s = scene(root)!!
        assertTrue(draws(s))
        s.dispatchWindowVisibilityChanged(View.GONE)
        assertFalse(draws(s))
        s.dispatchWindowVisibilityChanged(View.VISIBLE)
        assertTrue(draws(s))
        FloatingOli.closeSheet(a)
        assertFalse(s.isAttachedToWindow)
        assertFalse(s.scheduled)
    }

    @Test fun aStillPictureWithAnimationsOff() {
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        look("harbour", false)
        for ((where, v) in places()) {
            shot(v, "still-$where")
            val s = scene(v)!!
            assertFalse(where, draws(s))
            assertTrue(where, s.world.time > 0f)
        }
    }

    @Test fun theKeyboardCutsItOffAndNothingMoves() {
        look("winter", false)
        val s = OliSceneView(ctx, "winter", Palettes.winter.light)
        s.layout(0, 0, 800, 1500)
        s.layout(0, 0, 800, 700)
        assertEquals(1500, s.tall)
        s.layout(0, 0, 1800, 900)   // turned, or a wider window
        assertEquals(900, s.tall)
    }

    /** No words or icons lie straight on the picture, and their solid backing reads at 4.5:1. */
    @Test fun wordsHaveASolidBackingThatReads() {
        for (set in Palettes.all) for (dark in listOf(false, true)) {
            look(set.id, dark)
            for ((where, v) in places()) {
                var seen = 0
                fun walk(x: View, backing: Int?) {
                    val own = (x.background as? GradientDrawable)?.color?.defaultColor?.takeIf { it ushr 24 == 0xFF }
                    // the card itself lies under the picture; the screen's root too
                    val holds = x is ViewGroup && x.findViewWithTag<View>("oliScene") != null
                    val now = if (holds) null else own ?: backing
                    val words = x is TextView && x.text.isNotEmpty() || x is android.widget.ImageButton
                    if (words && x.visibility == View.VISIBLE && (x.parent as View).tag != "header" && !inHeader(x)) {
                        assertTrue("${set.id} dark=$dark $where: ${(x as? TextView)?.text ?: x.contentDescription}", now != null || x.background != null)
                        if (x is TextView && now != null) {
                            seen++
                            assertTrue("${set.id} dark=$dark $where: ${x.text}", contrast(x.currentTextColor, now) >= 4.5)
                        }
                    }
                    if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i), now)
                }
                walk(v, null)
                assertTrue("$where $seen", seen > 0)
            }
        }
    }

    // the full chat's title row stands above the picture, not on it
    private fun inHeader(x: View): Boolean {
        var v: View = x
        while (true) {
            if (v is LinearLayout && v.findViewWithTag<View>("headerTitle") != null && v.findViewWithTag<View>("oliScene") == null) return true
            v = v.parent as? View ?: return false
        }
    }
}
