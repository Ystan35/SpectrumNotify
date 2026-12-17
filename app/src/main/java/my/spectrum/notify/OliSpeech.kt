package my.spectrum.notify

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * The speaker button under Oli's replies (S1–S7). Sound only ever starts from that press. By default the phone's own
 * text-to-speech engine reads the reply (offline where the phone has the voice), in English or Malay by the reply's
 * language; with an AI key and "AI model" chosen in Settings, the reply text is sent to that provider's speech model.
 * One reply at a time: a new one, the mic, closing the chat or sheet, or a call (audio focus lost) stops it.
 * Main thread only.
 */
object OliSpeech {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: (() -> Unit)? = null
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var onEnd: (() -> Unit)? = null
    /** The reply being read (to tell "tap again stops" from "another reply"). */
    var speakingId: Any? = null; private set
    private val main by lazy { Handler(Looper.getMainLooper()) }

    val speaking: Boolean get() = speakingId != null

    /** Settings → AI assistant: speed choices (index 0..2). */
    val SPEEDS = listOf(0.8f, 1f, 1.2f)

    /** Reads [text] aloud for the reply [id]; [onStop] runs when it ends or is stopped (to reset the button). */
    fun speak(ctx: Context, id: Any, text: String, onStop: () -> Unit) {
        stop()
        val app = ctx.applicationContext
        val say = speakable(text)
        if (say.isBlank()) { onStop(); return }
        speakingId = id
        onEnd = onStop
        OliMood.set(OliMood.SPEAKING)
        if (!takeFocus(app)) { stop(); return }
        val s = OliSettings(app)
        if (s.voice == OliSettings.VOICE_AI && Prefs(app).aiKey.isNotEmpty()) aiVoice(app, id, say, s.speed)
        else phoneVoice(app, id, say, s.speed)
    }

    /** Stops whatever is being read. */
    fun stop() {
        pending = null
        try { tts?.stop() } catch (_: Exception) { }
        try { player?.stop() } catch (_: Exception) { }
        try { player?.release() } catch (_: Exception) { }
        player = null
        val was = speakingId != null
        speakingId = null
        focus?.let { f -> appCtx?.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(f) }
        focus = null
        val e = onEnd; onEnd = null
        if (was) { OliMood.set(OliMood.IDLE); e?.invoke() }
    }

    private var appCtx: Context? = null

    /** Other audio pauses while Oli reads; a call or another app taking the sound stops Oli. */
    private fun takeFocus(app: Context): Boolean {
        appCtx = app
        val am = app.getSystemService(AudioManager::class.java) ?: return true
        val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs())
            .setOnAudioFocusChangeListener { change -> if (change < 0) main.post { stop() } }
            .build()
        focus = f
        return am.requestAudioFocus(f) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun attrs() = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun phoneVoice(app: Context, id: Any, say: String, speed: Float) {
        val go = {
            val t = tts
            if (t != null && speakingId === id) {
                t.setAudioAttributes(attrs())
                t.language = if (malay(say)) Locale("ms", "MY") else Locale.UK
                t.setSpeechRate(speed)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(u: String?) {}
                    override fun onDone(u: String?) { main.post { if (speakingId === id) stop() } }
                    @Deprecated("Deprecated in Java") override fun onError(u: String?) { main.post { if (speakingId === id) stop() } }
                })
                if (t.speak(say, TextToSpeech.QUEUE_FLUSH, null, "oli") != TextToSpeech.SUCCESS) stop()
            }
        }
        if (ready && tts != null) { go(); return }
        pending = go
        if (tts == null) tts = TextToSpeech(app) { status ->
            main.post {
                ready = status == TextToSpeech.SUCCESS
                if (!ready) {
                    tts = null
                    android.widget.Toast.makeText(app, "This phone has no text-to-speech voice. Install one in the phone's settings.", android.widget.Toast.LENGTH_LONG).show()
                    stop()
                } else pending?.invoke()
                pending = null
            }
        }
    }

    /** The provider's speech model (OpenAI format: POST /audio/speech). Falls back to the phone's voice if it fails. */
    private fun aiVoice(app: Context, id: Any, say: String, speed: Float) {
        val p = Prefs(app)
        val base = p.aiBaseUrl; val key = p.aiKey
        Thread {
            val file = try { aiSpeech(app, base, key, say, speed) } catch (_: Exception) { null }
            main.post {
                if (speakingId !== id) return@post
                if (file == null) {
                    android.widget.Toast.makeText(app, "Your AI provider didn't read it out, so the phone's voice does.", android.widget.Toast.LENGTH_SHORT).show()
                    phoneVoice(app, id, say, speed)
                    return@post
                }
                try {
                    player = MediaPlayer().apply {
                        setAudioAttributes(attrs())
                        setDataSource(file.path)
                        setOnCompletionListener { if (speakingId === id) stop() }
                        setOnErrorListener { _, _, _ -> if (speakingId === id) stop(); true }
                        prepare(); start()
                    }
                } catch (_: Exception) { phoneVoice(app, id, say, speed) }
            }
        }.start()
    }

    private fun aiSpeech(app: Context, base: String, key: String, text: String, speed: Float): File? {
        if (!Ai.httpsOnly(base)) return null
        val c = URL(base.trim().trimEnd('/') + "/audio/speech").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false; c.requestMethod = "POST"; c.connectTimeout = 15000; c.readTimeout = 20000; c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "application/json")
            val body = org.json.JSONObject().put("model", "tts-1").put("voice", "alloy").put("input", text.take(4000))
                .put("response_format", "mp3").put("speed", speed.toDouble())
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode !in 200..299) return null
            val f = File(app.cacheDir, "oli_speech.mp3")
            c.inputStream.use { inp -> f.outputStream().use { inp.copyTo(it) } }
            return f.takeIf { it.length() > 0 }
        } finally { c.disconnect() }
    }

    // ---------------------------------------------------------------- what is read

    private val MALAY = Regex("""\b(saya|anda|kamu|awak|kelas|esok|hari ini|untuk|dengan|tidak|ada|sudah|belum|jam|pukul|dan|yang|ini|itu)\b""", RegexOption.IGNORE_CASE)
    private val ENGLISH = Regex("""\b(the|you|your|is|are|at|to|and|class|tomorrow|today|next)\b""", RegexOption.IGNORE_CASE)

    /** The reply is in Malay when its Malay words outnumber its English ones. */
    fun malay(text: String): Boolean = MALAY.findAll(text).count() > ENGLISH.findAll(text).count()

    /**
     * The reply as it should sound (S3): the answer text only, no bullets or links; times naturally ("10:00" as
     * "10 o'clock", "14:30" as "2:30 PM"); course and room codes letter by letter ("WIX1003" as "W I X 1 0 0 3").
     */
    fun speakable(text: String): String {
        var t = text
        t = t.replace(Regex("""https?://\S+"""), "")
        t = t.replace("•", "").replace("·", ",").replace("→", " to ").replace("–", " to ")
        t = Regex("""\b([01]?\d|2[0-3])[:.]([0-5]\d)\b(?!\s*(?:am|pm))""", RegexOption.IGNORE_CASE).replace(t) { m ->
            val h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
            val h12 = if (h % 12 == 0) 12 else h % 12
            when {
                h == 0 && min == 0 -> "midnight"
                h == 12 && min == 0 -> "12 noon"
                min == 0 && h < 12 -> "$h12 o'clock"
                min == 0 -> "$h12 PM"
                else -> "$h12:${"%02d".format(min)} ${if (h < 12) "AM" else "PM"}"
            }
        }
        // codes: 2–4 capitals then digits (WIX1003, MM4, DK1, KK12), spelt out
        t = Regex("""\b([A-Z]{2,4})(\d{1,4})([A-Z]?)\b""").replace(t) { m ->
            (m.groupValues[1] + m.groupValues[2] + m.groupValues[3]).toCharArray().joinToString(" ")
        }
        t = t.replace(Regex("""[ \t]+"""), " ")
        // a new line is a pause: after "2 classes tomorrow:" just a space, otherwise a full stop
        t = t.replace(Regex("""([.:!?])\s*\n\s*"""), "$1 ").replace(Regex("""\s*\n\s*"""), ". ")
        return t.replace("..", ".").trim()
    }
}
