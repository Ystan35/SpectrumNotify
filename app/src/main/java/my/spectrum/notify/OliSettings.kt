package my.spectrum.notify

import android.content.Context

/** Settings → AI assistant → Floating Oli and Speak button (O7, S7). Kept in "oli" preferences. */
class OliSettings(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("oli", Context.MODE_PRIVATE)

    /** [OliOffers.MODE_OFF], [OliOffers.MODE_WAVE] or [OliOffers.MODE_GENTLE] (default). */
    var offers: Int
        get() = sp.getInt("offersMode", OliOffers.MODE_GENTLE)
        set(v) { sp.edit().putInt("offersMode", v).apply() }
    /** 0 = follow the phone's animation setting, 1 = still (only the eyes change). */
    var movement: Int
        get() = sp.getInt("movement", 0)
        set(v) { sp.edit().putInt("movement", v).apply() }
    var hideInClass: Boolean
        get() = sp.getBoolean("hideInClass", true)
        set(v) { sp.edit().putBoolean("hideInClass", v).apply() }
    /** Which side the owlet sits on: true = right (default). */
    var right: Boolean
        get() = sp.getBoolean("right", true)
        set(v) { sp.edit().putBoolean("right", v).apply() }
    /** How far above its usual place the owlet was dragged, in dp. */
    var liftDp: Int
        get() = sp.getInt("liftDp", 0)
        set(v) { sp.edit().putInt("liftDp", v).apply() }
    fun resetPosition() = sp.edit().remove("right").remove("liftDp").apply()

    var speakButton: Boolean
        get() = sp.getBoolean("speak", true)
        set(v) { sp.edit().putBoolean("speak", v).apply() }
    /** [VOICE_PHONE] (default) or [VOICE_AI]. */
    var voice: Int
        get() = sp.getInt("voice", VOICE_PHONE)
        set(v) { sp.edit().putInt("voice", v).apply() }
    /** Index into [OliSpeech.SPEEDS]: 0.8x, 1x (default), 1.2x. */
    var speedIdx: Int
        get() = sp.getInt("speed", 1)
        set(v) { sp.edit().putInt("speed", v).apply() }
    val speed: Float get() = OliSpeech.SPEEDS.getOrElse(speedIdx) { 1f }

    /** The one-time "Oli floats now" note for people updating from a version with Oli in the header. */
    var floatsNoted: Boolean
        get() = sp.getBoolean("floatsNoted", false)
        set(v) { sp.edit().putBoolean("floatsNoted", v).apply() }

    companion object {
        const val VOICE_PHONE = 0
        const val VOICE_AI = 1
    }
}

/** Oli's six states (O4) and speaking (S5), shared by the floating owlet, its sheet and the chat. */
enum class OliMood(val art: Int, val said: String) {
    IDLE(R.drawable.oli_owlet_idle, ""),
    LISTENING(R.drawable.oli_owlet_listening, "Oli is listening"),
    SPEAKING(R.drawable.oli_owlet_speaking, "Oli is reading the answer"),
    THINKING(R.drawable.oli_owlet_thinking, "Oli is thinking"),
    OFFER(R.drawable.oli_owlet_offer, "Oli has a suggestion"),
    DONE(R.drawable.oli_owlet_done, "Done"),
    CANT(R.drawable.oli_owlet_cant, "Oli couldn't help with that");

    companion object {
        @Volatile var now: OliMood = IDLE; private set
        private val listeners = java.util.concurrent.CopyOnWriteArrayList<(OliMood) -> Unit>()
        fun listen(l: (OliMood) -> Unit) { listeners.add(l) }
        fun unlisten(l: (OliMood) -> Unit) { listeners.remove(l) }
        /** Done and can't-help go back to idle by themselves after a moment (the owlet does that). */
        fun set(m: OliMood) { now = m; for (l in listeners) l(m) }
    }
}
