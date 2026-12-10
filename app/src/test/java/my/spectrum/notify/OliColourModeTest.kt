package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Oli changes the colour mode when asked; questions about it and other sentences are left alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OliColourModeTest {
    private fun ask(q: String) = Assistant.colourModeAsk(q)

    @Test fun darkMode() = listOf("dark mode", "switch to dark mode", "turn on dark mode please", "night mode", "set the app to dark",
        "use dark theme", "turn off light mode", "tukar ke mode gelap").forEach { assertEquals(it, 2, ask(it)) }

    @Test fun lightMode() = listOf("light mode", "switch to light mode", "turn off dark mode", "change to light theme", "go light")
        .forEach { assertEquals(it, 1, ask(it)) }

    @Test fun followThePhone() = listOf("follow my phone's theme", "use the system theme", "match my phone colours", "phone mode")
        .forEach { assertEquals(it, 0, ask(it)) }

    @Test fun questionsAndOtherSentencesAreLeftAlone() = listOf(
        "where is the setting for dark mode", "how do I turn on dark mode", "is it dark outside", "when is my next class",
        "remind me to switch off the light at 11pm", "will it rain tonight", "bus to KK12 at night",
        "please switch off the lights in the lab before you go home",
    ).forEach { assertNull(it, ask(it)) }
}
