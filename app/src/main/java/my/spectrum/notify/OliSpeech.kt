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
 * Oli's voice: the speaker button under Oli's replies (S1–S7), and Walk me there's spoken lines ([announce]). Sound only
 * ever starts from a press (or a walk you started with Voice on). By default the phone's own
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

    private object Announcing

    /**
     * A short spoken line that cannot wait (Walk me there's "In 50 m, turn left"), in Oli's voice: the AI voice when its
     * recording of these words is already kept, else the phone voice at once, and the AI recording is fetched in the
     * background so the same words sound like Oli next time.
     */
    fun announce(ctx: Context, text: String) {
        stop()
        val app = ctx.applicationContext
        if (text.isBlank()) return
        speakingId = Announcing
        if (!takeFocus(app)) { stop(); return }
        val s = OliSettings(app)
        val p = Prefs(app)
        val ai = s.voice == OliSettings.VOICE_AI && p.aiKey.isNotEmpty()
        val kept = if (ai) keptClip(app, p.aiBaseUrl, text, s) else null
        if (kept != null) play(app, Announcing, kept, text, s.speed)
        else {
            phoneVoice(app, Announcing, text, s.speed)
            if (ai) { val base = p.aiBaseUrl; val key = p.aiKey; Thread { try { aiSpeech(app, base, key, text, s.speed) } catch (_: Exception) { } }.start() }
        }
    }

    /** Settings' "Hear Oli": a sample in the chosen voice. */
    fun preview(ctx: Context, onStop: () -> Unit = {}) =
        speak(ctx, "preview", "Hi, I'm Oli! Your next class is at 10 o'clock in D K 1. You have plenty of time.", onStop)

    /** The phone's voices for English and Malay, best first: (name, label); [cb] runs on the main thread. */
    fun phoneVoices(ctx: Context, cb: (List<Pair<String, String>>) -> Unit) {
        val app = ctx.applicationContext
        val list = {
            val vs = try { tts?.voices.orEmpty() } catch (_: Exception) { emptySet() }
            cb(vs.filter { it.locale.language in setOf("en", "ms") && !it.features.orEmpty().contains("notInstalled") }
                .sortedWith(compareBy({ it.locale.language != "en" }, { it.locale.country }, { -it.quality }, { it.isNetworkConnectionRequired }, { it.name }))
                .map { v ->
                    val lang = v.locale.getDisplayName(Locale.ENGLISH)
                    v.name to "$lang · ${v.name.substringAfterLast("-x-").substringBefore("-").ifEmpty { v.name }}" +
                        (if (v.isNetworkConnectionRequired) " · online" else "") + (if (v.quality >= android.speech.tts.Voice.QUALITY_HIGH) " · natural" else "")
                })
        }
        if (ready && tts != null) { list(); return }
        if (tts == null) tts = TextToSpeech(app) { status -> main.post { ready = status == TextToSpeech.SUCCESS; if (!ready) tts = null; list() } }
        else main.postDelayed({ list() }, 800)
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
                val ms = malay(say)
                t.language = if (ms) Locale("ms", "MY") else Locale.UK
                // Oli's voice: the one chosen in Settings, else the most natural one installed for the language,
                // a little higher and at the character's pace (warmer than the engine's default)
                val st = OliSettings(app)
                pickVoice(t, st.phoneVoice, if (ms) "ms" else "en")?.let { v -> try { t.voice = v } catch (_: Exception) { } }
                t.setPitch(st.style.pitch)
                t.setSpeechRate(speed * st.style.pace)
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

    /** [chosen] when the phone has it in that language, else the best quality voice that works offline, else any. */
    private fun pickVoice(t: TextToSpeech, chosen: String, lang: String): android.speech.tts.Voice? {
        val vs = try { t.voices.orEmpty() } catch (_: Exception) { return null }.filter { it.locale.language == lang && !it.features.orEmpty().contains("notInstalled") }
        vs.firstOrNull { it.name == chosen }?.let { return it }
        return vs.sortedWith(compareBy({ it.isNetworkConnectionRequired }, { -it.quality }, { it.locale.country != "GB" && it.locale.country != "MY" })).firstOrNull()
    }

    /** Plays a recorded answer; the phone voice reads it if the file won't play. */
    private fun play(app: Context, id: Any, file: File, say: String, speed: Float) {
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

    /** The provider's speech model (Gemini's own, or OpenAI format: POST /audio/speech). Falls back to the phone's voice if it fails. */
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
                play(app, id, file, say, speed)
            }
        }.start()
    }

    /** Gemini's speech model (Google AI Studio keys); Gemini's OpenAI-style address has no /audio/speech. */
    const val GEMINI_TTS = "gemini-2.5-flash-preview-tts"
    private const val GEMINI_HOST = "generativelanguage.googleapis.com"

    /** The kept recording of [text] in this voice, if any (answers and walking lines are said again often). */
    private fun clipFile(app: Context, base: String, text: String, s: OliSettings): File {
        val gemini = Ai.host(base) == GEMINI_HOST
        val id = listOf(Ai.host(base), s.style.name, s.speed, text).joinToString("|")
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        return File(File(app.cacheDir, "oli_voice").apply { mkdirs() }, h + if (gemini) ".wav" else ".mp3")
    }

    private fun keptClip(app: Context, base: String, text: String, s: OliSettings): File? = clipFile(app, base, text, s).takeIf { it.length() > 0 }

    /** At most this many recordings are kept; the oldest go first. */
    private const val KEEP_CLIPS = 120

    private fun aiSpeech(app: Context, base: String, key: String, text: String, speed: Float): File? {
        if (!Ai.httpsOnly(base)) return null
        val s = OliSettings(app)
        val f = clipFile(app, base, text, s)
        if (f.length() > 0) { f.setLastModified(System.currentTimeMillis()); return f }
        val ok = if (Ai.host(base) == GEMINI_HOST) geminiSpeech(key, text, s.style, f) else openAiSpeech(base, key, text, speed, s.style, f)
        if (!ok) { f.delete(); return null }
        f.parentFile?.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_CLIPS)?.forEach { it.delete() }
        return f
    }

    private fun openAiSpeech(base: String, key: String, text: String, speed: Float, style: OliVoiceStyle, out: File): Boolean {
        val c = URL(base.trim().trimEnd('/') + "/audio/speech").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false; c.requestMethod = "POST"; c.connectTimeout = 15000; c.readTimeout = 20000; c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "application/json")
            val body = org.json.JSONObject().put("model", "tts-1").put("voice", style.openai).put("input", text.take(4000))
                .put("response_format", "mp3").put("speed", speed.toDouble())
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode !in 200..299) return false
            c.inputStream.use { inp -> out.outputStream().use { inp.copyTo(it) } }
            return out.length() > 0
        } finally { c.disconnect() }
    }

    /** Gemini's speech: the words with how to say them, in the character's voice; 24 kHz 16-bit mono PCM, kept as WAV. */
    private fun geminiSpeech(key: String, text: String, style: OliVoiceStyle, out: File): Boolean {
        val c = URL("https://$GEMINI_HOST/v1beta/models/$GEMINI_TTS:generateContent").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false; c.requestMethod = "POST"; c.connectTimeout = 15000; c.readTimeout = 30000; c.doOutput = true
            c.setRequestProperty("x-goog-api-key", key)
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(geminiBody(text, style).toString().toByteArray()) }
            if (c.responseCode !in 200..299) return false
            val pcm = geminiPcm(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }) ?: return false
            out.outputStream().use { it.write(wav(pcm, 24000)) }
            return true
        } finally { c.disconnect() }
    }

    internal fun geminiBody(text: String, style: OliVoiceStyle): org.json.JSONObject = org.json.JSONObject()
        .put("contents", org.json.JSONArray().put(org.json.JSONObject().put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", style.style + ": " + text.take(3000))))))
        .put("generationConfig", org.json.JSONObject().put("responseModalities", org.json.JSONArray().put("AUDIO"))
            .put("speechConfig", org.json.JSONObject().put("voiceConfig", org.json.JSONObject().put("prebuiltVoiceConfig", org.json.JSONObject().put("voiceName", style.gemini)))))

    /** The audio of a Gemini reply (base64 PCM in candidates[0].content.parts[].inlineData.data), or null. */
    internal fun geminiPcm(body: String): ByteArray? = try {
        val parts = org.json.JSONObject(body).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        (0 until parts.length()).firstNotNullOfOrNull { i -> parts.getJSONObject(i).optJSONObject("inlineData")?.optString("data")?.takeIf { it.isNotEmpty() } }
            ?.let { java.util.Base64.getMimeDecoder().decode(it) }?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) { null }

    /** 16-bit mono PCM with a WAV header, so MediaPlayer can play it. */
    internal fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44 + pcm.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(pcm.size).put(pcm)
        return b.array()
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
