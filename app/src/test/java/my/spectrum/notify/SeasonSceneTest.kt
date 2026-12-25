package my.spectrum.notify

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

/** The living headers: every theme in every weather, nothing over the words, and no frames where nobody looks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SeasonSceneTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    @After fun backToHarbour() = Ui.use(false, false, "")

    /** A header 400 box units wide, the words at its sides ending at 62; one pixel to a unit. */
    private class Header(theme: String, night: Boolean, sky: Sky, left: Float = 150f, right: Float = 300f) {
        val world = World(theme, night, false).apply { layout(400f, left, right, 62f); weather(sky, instantly = true) }
        val painter = Painter(world, SceneColours(theme, night, false))
        val picture: Bitmap = Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)
        fun run(seconds: Float) = repeat((seconds / DT).toInt()) { world.step(); painter.stepGrass() }
        fun draw(bare: Boolean = false) { picture.eraseColor(0); painter.draw(Canvas(picture), bare) }
    }

    @Test fun everyThemeDrawsInEveryWeatherByDayAndNightForAMinute() {
        for (set in Palettes.all) for (night in listOf(false, true)) for (sky in Sky.values()) {
            val h = Header(set.id, night, sky)
            for (second in 0 until 60) {
                if (second % 9 == 5) h.world.creature.tap()
                h.run(1f)
                h.draw()
                val c = h.world.creature
                assertTrue("${set.id} $sky ${c.act} ${c.x} ${c.y}", c.x in 0f..400f && c.y in 0f..101f)
            }
        }
    }

    /** By day and night, with a wide gap and with one too narrow for a tree: nothing above the words' bottom beside it. */
    @Test fun whatMovesOrStandsStaysOutOfTheWords() {
        val row = IntArray(400)
        for (set in Palettes.all) for (sky in listOf(Sky.CLEAR, Sky.STORM)) for (night in listOf(false, true)) for (right in intArrayOf(300, 180)) {
            val h = Header(set.id, night, sky, 150f, right.toFloat())
            if (right == 180) assertFalse(set.id, h.world.hasTree)
            for (step in 0 until 120) {
                if (step % 37 == 11) h.world.creature.tap()
                h.run(.25f)
                h.draw(bare = true)
                for (y in 34 until 62) {
                    h.picture.getPixels(row, 0, 400, 0, y, 400, 1)
                    for (x in 0 until 400) {
                        if (x >= 142 && x < right + 8 || row[x] ushr 24 <= 12) continue
                        throw AssertionError("${set.id} $sky night=$night gap to $right: ${h.world.creature.act} at $x,$y after ${h.world.time} s")
                    }
                }
            }
        }
    }

    /** A scene 400 by 90 px, one px to a box unit, as Home lays it out. */
    private fun placed(season: String, p: Palette) = SeasonScene(ctx, season, p).apply {
        layout(0, 0, 400, 90)
        place(150f, 300f, 52f)
    }

    /** The whole picture behind the words; a star or a speck may cross a letter, a cloud or a beam may not: 98 in 100. */
    @Test fun theWordsReadOverTheWholePictureInEveryWeather() {
        val picture = Bitmap.createBitmap(400, 90, Bitmap.Config.ARGB_8888)
        val row = IntArray(400)
        for (set in Palettes.all) for (p in set.variants) for (sky in Sky.values()) {
            val scene = placed(set.id, p)
            scene.world.weather(sky, instantly = true)
            val need = if (p.highContrast) 7.0 else 4.5
            for (moment in 0 until 5) {
                scene.run(120)
                scene.draw(Canvas(picture))
                var all = 0
                var poor = 0
                for (y in 24 until 52) {
                    picture.getPixels(row, 0, 400, 0, y, 400, 1)
                    for (x in 0 until 400) {
                        if (x >= 142 && x < 308) continue
                        all++
                        if (contrast(p.onHeaderBand, row[x]) < need) poor++
                    }
                }
                assertTrue("${set.id} $sky dark=${p.dark} hc=${p.highContrast}: $poor of $all", poor * 50 <= all)
            }
        }
    }

    /** Five minutes of each: nothing hangs in the air, and nothing snaps up or down. */
    @Test fun everyCreatureLandsAndMovesWithoutSnapping() {
        for (set in Palettes.all) for (sky in Sky.values()) {
            val h = Header(set.id, true, sky)
            val c = h.world.creature
            var last = c.y
            for (step in 0 until 9_000) {
                if (step % 700 == 350) c.tap()
                h.world.step()
                val where = "${set.id} $sky ${c.act} t=${c.t} x=${c.x} step $step"
                assertTrue("never ends: $where", c.t < 30f)
                if (c.t == 0f) assertTrue("in the air between actions, h=${c.h}: $where", c.h < .5f && c.base.isNaN())
                else assertTrue("snaps from $last to ${c.y}: $where", kotlin.math.abs(c.y - last) <= 8f)
                last = c.y
            }
        }
    }

    @Test fun theSameSeedGivesTheSamePicture() {
        for (set in Palettes.all) {
            val a = Header(set.id, true, Sky.RAIN)
            val b = Header(set.id, true, Sky.RAIN)
            a.run(12f); b.run(12f); a.draw(); b.draw()
            assertTrue(set.id, a.picture.sameAs(b.picture))
        }
    }

    @Test fun weatherCodesGiveTheSky() {
        for ((code, sky) in listOf(0 to Sky.CLEAR, 1 to Sky.CLEAR, 2 to Sky.CLOUDY, 3 to Sky.CLOUDY, 45 to Sky.CLOUDY, 48 to Sky.CLOUDY,
            51 to Sky.RAIN, 65 to Sky.RAIN, 82 to Sky.RAIN, 95 to Sky.STORM, 99 to Sky.STORM, 40 to Sky.CLEAR)) assertEquals("$code", sky, Weather.skyOf(code, 0.0))
        assertEquals(Sky.RAIN, Weather.skyOf(0, 0.2))
        assertEquals(Sky.CLEAR, Weather.skyOf(0, 0.1))
    }

    @Test fun theKeptForecastIsReadForTheHourAndOldOrMissingIsClear() {
        val prefs = ctx.getSharedPreferences("weather", 0)
        val now = LocalDateTime.now(ZoneId.of("Asia/Kuala_Lumpur")).withMinute(0).withSecond(0).withNano(0)
        val hour = "%sT%02d:00".format(now.toLocalDate(), now.hour)
        val json = """{"hourly":{"time":["$hour"],"weather_code":[95],"precipitation":[1.5]}}"""
        prefs.edit().clear().commit()
        assertEquals(Sky.CLEAR, Weather.sky(ctx, now))
        prefs.edit().putString("json", json).putLong("at", System.currentTimeMillis()).commit()
        assertEquals(Sky.STORM, Weather.sky(ctx, now))
        prefs.edit().putLong("at", System.currentTimeMillis() - 13 * 3600_000L).commit()
        assertEquals(Sky.CLEAR, Weather.sky(ctx, now))
        prefs.edit().clear().commit()
    }

    @Test fun aForecastKeptFromAnOlderRequestIsFetchedAgainOnce() {
        val now = 10_000_000_000L
        assertTrue(Weather.wantsFetch(0, now, now))
        assertFalse(Weather.wantsFetch(2, now, now))
        assertTrue(Weather.wantsFetch(2, now - 3 * 3600_000L, now))
    }

    @Test fun thisHoursRainIsTheSumUnderTheNextStamp() {
        val prefs = ctx.getSharedPreferences("weather", 0)
        val now = LocalDateTime.of(2026, 12, 24, 23, 40)
        val json = """{"hourly":{"time":["2026-12-24T23:00","2026-12-25T00:00"],"weather_code":[0,0],"precipitation":[0,0.4]}}"""
        prefs.edit().putString("json", json).putLong("at", System.currentTimeMillis()).commit()
        assertEquals(Sky.RAIN, Weather.sky(ctx, now))
        prefs.edit().clear().commit()
    }

    @Test fun extraRedrawsStartNoSecondFrameLoop() {
        val scene = shown()
        repeat(5) { assertTrue(draws(scene)) }
        val before = scene.ticks
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(45))
        assertTrue("${scene.ticks - before}", scene.ticks - before in 1..2)
    }

    @Test fun aStallIsNotCaughtUp() {
        val scene = shown()
        val now = SystemClock.uptimeMillis()
        scene.advance(now)
        val before = scene.world.time
        scene.advance(now + 5_000)
        assertEquals(before + 3 * DT, scene.world.time, .001f)
        scene.advance(now + 5_033)
        assertEquals(before + 4 * DT, scene.world.time, .001f)
    }

    @Test fun afterAMinuteWithoutATouchItRests() {
        val scene = shown()
        val now = SystemClock.uptimeMillis()
        SeasonScene.touched()
        scene.advance(now + 59_000)
        assertFalse(scene.world.resting)
        scene.advance(now + 61_000)
        assertTrue(scene.world.resting)
    }

    @Test fun batterySaverSwitchedOnStopsTheFrames() {
        val scene = shown()
        assertTrue(draws(scene))
        val power = shadowOf(ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
        power.setIsPowerSaveMode(true)
        try {
            scene.onWindowFocusChanged(true)
            assertFalse(draws(scene))
        } finally {
            power.setIsPowerSaveMode(false)
        }
    }

    @Test fun aTapStartsEveryCreaturesTrick() {
        for (set in Palettes.all) for (right in floatArrayOf(300f, 180f)) {
            val c = Header(set.id, true, Sky.CLEAR, 150f, right).world.creature
            c.tap()
            assertEquals("${set.id} $right", c.trick, c.act)
        }
    }


    private fun shown(): SeasonScene {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val scene = a.seasonHeader(a.headerRow("Wed 30 Sep", toolbox = true)) as SeasonScene
        a.setContentView(scene)
        shadowOf(Looper.getMainLooper()).idle()
        return scene
    }

    private fun draws(scene: SeasonScene): Boolean {
        scene.draw(Canvas(Bitmap.createBitmap(maxOf(1, scene.width), maxOf(1, scene.height), Bitmap.Config.ARGB_8888)))
        return scene.scheduled
    }

    @Test fun aHiddenWindowAsksForNoMoreFrames() {
        val scene = shown()
        assertTrue(draws(scene))
        scene.dispatchWindowVisibilityChanged(View.GONE)
        assertFalse(draws(scene))
    }

    @Test fun withAnimationsOffThereIsOneStillPicture() {
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            val scene = shown()
            assertFalse(draws(scene))
            assertTrue(scene.world.time > 0f)
        } finally {
            Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun aNarrowGapHasNoTree() {
        val scene = SeasonScene(ctx, "winter", Palettes.winter.light)
        scene.layout(0, 0, 1080, 240)
        scene.place(0f, 1080f)
        assertTrue(scene.hasTree)
        scene.place(500f, 520f)
        assertFalse(scene.hasTree)
    }

    @Test fun everyThemeHasItsSceneInEitherContrast() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        for (contrasted in listOf(false, true)) for (set in Palettes.all) {
            Ui.use(false, contrasted, set.id)
            assertTrue(set.id, a.seasonHeader(a.headerRow("", toolbox = true)) is SeasonScene)
        }
    }

    /** The date is written after the first layout; the tree must not stay where an empty title would put it. */
    @Test fun theTreeMakesRoomForADateWrittenLater() {
        Ui.use(false, false, "winter")
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = a.headerRow("", toolbox = true)
        val scene = a.seasonHeader(row) as SeasonScene
        a.setContentView(scene)
        shadowOf(Looper.getMainLooper()).idle()
        val title = row.findViewWithTag<TextView>("headerTitle")
        val before = scene.gapLeft
        title.text = "Wed 30 Sep"
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("$before ${scene.gapLeft}", scene.gapLeft >= before + title.paint.measureText("Wed 30 Sep") - .5f)
    }

    /** The light variant too: its high contrast header is dark with white words, so it gets the night colours. */
    @Test fun inHighContrastWhiteReadsOnEveryNightSkyAndHill() {
        val white = 0xFFFFFFFF.toInt()
        for (set in Palettes.all) for (p in listOf(set.highContrastLight, set.highContrastDark)) {
            val scene = SeasonScene(ctx, set.id, p)
            assertEquals(set.id, white, p.onHeaderBand)
            for (bg in scene.hillColour + p.headerBand + scene.sky2)
                assertTrue("${set.id} ${Integer.toHexString(bg)} ${contrast(white, bg)}", contrast(white, bg) >= 7.0)
        }
    }

    /** By day the words are drawn in the palette's own colour over the sky's two ends. */
    @Test fun theWordsReadOnEverySkyByDayAndNight() {
        for (set in Palettes.all) for (p in set.variants) {
            val scene = SeasonScene(ctx, set.id, p)
            for (bg in intArrayOf(p.headerBand, scene.sky2))
                assertTrue("${set.id} ${Integer.toHexString(bg)} ${contrast(p.onHeaderBand, bg)}", contrast(p.onHeaderBand, bg) >= if (p.highContrast) 7.0 else 4.5)
        }
    }

    /** Winter's northern lights lie over the sky behind the date and "Aa": white stays readable with both bands stacked. */
    @Test fun inHighContrastWhiteReadsThroughTheNorthernLights() {
        val white = 0xFFFFFFFF.toInt()
        for (p in listOf(Palettes.winter.highContrastLight, Palettes.winter.highContrastDark)) {
            val scene = SeasonScene(RuntimeEnvironment.getApplication(), "winter", p)
            for (sky in intArrayOf(p.headerBand, scene.sky2)) {
                val under = scene.lights.fold(sky) { below, band -> blend(band, below, band ushr 24) }
                assertTrue("${Integer.toHexString(sky)} ${contrast(white, under)}", contrast(white, under) >= 7.0)
            }
        }
    }
}
