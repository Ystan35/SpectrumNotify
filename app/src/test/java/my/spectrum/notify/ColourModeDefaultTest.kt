package my.spectrum.notify

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** New installs follow the phone; an update keeps the Light that was the default before 0.39.1, and any choice stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ColourModeDefaultTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private val sp get() = ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
    private fun mode() = sp.getInt("themeMode", 0)   // the app's own default

    @Before fun clean() { sp.edit().clear().commit() }

    @Test fun freshInstallFollowsThePhone() { keepLightOnUpdate(ctx, 0, 106); assertEquals(0, mode()) }
    @Test fun updateFromBeforeKeepsLight() { keepLightOnUpdate(ctx, 105, 106); assertEquals(1, mode()) }
    @Test fun aChoiceMadeBeforeStays() { sp.edit().putInt("themeMode", 2).commit(); keepLightOnUpdate(ctx, 105, 106); assertEquals(2, mode()) }
    @Test fun laterUpdatesLeavePhoneAlone() { keepLightOnUpdate(ctx, 106, 107); assertEquals(0, mode()) }
}
