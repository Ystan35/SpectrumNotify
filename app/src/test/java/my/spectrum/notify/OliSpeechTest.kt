package my.spectrum.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the speaker reads (#52 S3): the answer only, times and codes said naturally; the language picks the voice. */
class OliSpeechTest {
    @Test fun timesAreSaidNaturally() {
        assertEquals("Lecture at 10 o'clock", OliSpeech.speakable("Lecture at 10:00"))
        assertEquals("Ends at 2 PM", OliSpeech.speakable("Ends at 14:00"))
        assertEquals("From 9:30 AM to 2:45 PM", OliSpeech.speakable("From 09:30–14:45"))
        assertEquals("At 12 noon or midnight", OliSpeech.speakable("At 12:00 or 00:00"))
        // a time already with am/pm is left alone
        assertEquals("At 8:30am", OliSpeech.speakable("At 8:30am"))
    }

    @Test fun codesLetterByLetter() {
        assertEquals("W I X 1 0 0 3 is in M M 4", OliSpeech.speakable("WIX1003 is in MM4"))
        assertEquals("Bus from K K 1 2", OliSpeech.speakable("Bus from KK12"))
        // ordinary capitals stay words
        assertEquals("UM Central", OliSpeech.speakable("UM Central"))
    }

    @Test fun bulletsAndLinksAreNotRead() {
        val s = OliSpeech.speakable("2 classes tomorrow:\n• 10:00 HCI\n• Open https://spectrum.um.edu.my/x")
        assertFalse(s, "•" in s || "http" in s)
        assertTrue(s, s.startsWith("2 classes tomorrow: 10 o'clock HCI. Open"))
    }

    @Test fun malayRepliesGetTheMalayVoice() {
        assertTrue(OliSpeech.malay("Kelas anda esok ada di MM4 dan saya akan ingatkan"))
        assertFalse(OliSpeech.malay("Your next class is tomorrow at 10:00 in MM4"))
    }

    // ---- Oli's voice: Gemini speech, youthful and bright by default

    @Test fun geminiAskIsInTheCharactersVoice() {
        val b = OliSpeech.geminiBody("Hi there", OliVoiceStyle.YOUTHFUL).toString()
        assertTrue(b, "\"voiceName\":\"Leda\"" in b && "\"AUDIO\"" in b && "bright, youthful" in b && b.contains("Hi there"))
        assertTrue(OliSpeech.geminiBody("x", OliVoiceStyle.WARM).toString().contains("Aoede"))
    }

    @Test fun geminiAudioBecomesAWav() {
        val pcm = ByteArray(480) { (it % 7).toByte() }
        val body = """{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;codec=pcm;rate=24000","data":"${java.util.Base64.getEncoder().encodeToString(pcm)}"}}]}}]}"""
        val got = OliSpeech.geminiPcm(body)!!
        assertEquals(pcm.toList(), got.toList())
        val w = OliSpeech.wav(got, 24000)
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4)); assertEquals(44 + pcm.size, w.size)
        assertEquals(null, OliSpeech.geminiPcm("""{"error":{"message":"no"}}"""))
    }
}
