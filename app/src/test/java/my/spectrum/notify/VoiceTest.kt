package my.spectrum.notify

import android.speech.SpeechRecognizer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Push to talk: picking the transcript, the error lines, and the switch travelling in backups. */
class VoiceTest {
    @Test fun bestSkipsBlankAndTrims() = assertEquals("next class", Voice.best(listOf("  ", " next class ", "next glass"), null))

    @Test fun bestPicksHighestConfidence() =
        assertEquals("next class", Voice.best(listOf("next glass", "next class", " "), floatArrayOf(0.4f, 0.9f, 0.95f)))

    @Test fun bestWithNothingIsNull() {
        assertNull(Voice.best(null, null))
        assertNull(Voice.best(emptyList(), floatArrayOf()))
        assertNull(Voice.best(listOf("", "  "), floatArrayOf(0.5f, 0.6f)))
    }

    @Test fun bestIgnoresScoresThatDoNotFit() {
        // too few scores, or none given (all 0 / -1): the first non-blank result
        assertEquals("a", Voice.best(listOf("a", "b"), floatArrayOf(0.9f)))
        assertEquals("a", Voice.best(listOf("a", "b"), floatArrayOf(-1f, -1f)))
    }

    @Test fun joinKeepsTypedText() {
        assertEquals("hello", Voice.join("", "hello"))
        assertEquals("bus to kk10", Voice.join("bus ", "to kk10"))
        assertEquals("hi there", Voice.join("hi", "there"))
    }

    @Test fun errorLines() {
        assertNull(Voice.errorText(SpeechRecognizer.ERROR_CLIENT))
        for (c in listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) assertTrue(Voice.errorText(c)!!.contains("No speech"))
        for (c in listOf(SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
            assertTrue(Voice.errorText(c)!!.contains("offline voice pack"))
        for (c in listOf(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_AUDIO)) assertTrue(Voice.errorText(c)!!.contains("busy"))
        assertTrue(Voice.errorText(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)!!.contains("Microphone access"))
        assertNotNull(Voice.errorText(999))
    }

    @Test fun languageFallbackOnlyWhileHeld() {
        val missing = SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
        assertTrue(Voice.retryWithDefault(missing, onDevice = true, stopped = false))
        assertTrue(Voice.retryWithDefault(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, onDevice = true, stopped = false))
        // released already: report it, never record again with nobody to stop it
        assertFalse(Voice.retryWithDefault(missing, onDevice = true, stopped = true))
        assertFalse(Voice.retryWithDefault(missing, onDevice = false, stopped = false))
        assertFalse(Voice.retryWithDefault(SpeechRecognizer.ERROR_NETWORK, onDevice = true, stopped = false))
    }

    private fun settings(v: String) = JSONObject().put("app", "SpectrumNotify settings").put("prefs", JSONObject()
        .put("settings", JSONObject(v))).toString()

    @Test fun voiceSwitchTravelsInBackups() {
        val ok = SettingsBackup.read(settings("""{"voiceInput":{"t":"b","v":false}}"""))
        assertEquals(false, ok.values.getValue("settings")["voiceInput"])
        // a text "false" would crash Prefs.getBoolean: left out
        val bad = SettingsBackup.read(settings("""{"voiceInput":{"t":"s","v":"false"}}"""))
        assertFalse(bad.values.getValue("settings").containsKey("voiceInput"))
        assertEquals(1, bad.skipped)
    }
}
