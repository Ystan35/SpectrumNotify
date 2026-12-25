package my.spectrum.notify

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Settings (plain) + token (Android Keystore-backed encrypted storage). */
class Prefs(ctx: Context) {
    companion object {
        /** 1, 2 and 3 hours, 1 and 2 days, 1 week. */
        val TEST_REMINDS = listOf(60, 120, 180, 1440, 2880, 10080)

        private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

        /**
         * True when the saved Moodle is UM's (or none is saved yet). UM's semester dates, timetable list and
         * shuttle only fit UM; read straight from the file because the month grid asks for every day cell.
         */
        fun isUm(ctx: Context): Boolean {
            val raw = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("site", null).orEmpty()
            val host = raw.trim().replace(SCHEME, "").substringBefore('/').substringBefore(':').lowercase()
            return host.isEmpty() || host == "um.edu.my" || host.endsWith(".um.edu.my")
        }
    }

    private val app = ctx.applicationContext
    private val sp: SharedPreferences = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val health: SharedPreferences = app.getSharedPreferences("health", Context.MODE_PRIVATE)

    // opening the encrypted store unlocks its keys in the Android Keystore: slow (hundreds of ms on a phone, seconds on
    // a slow one), so it is opened once per app process and shared, not again for every Prefs(ctx) (3 s of the
    // Home screen's start went on this). Keyed to the application, so a fresh app (tests) gets a fresh store.
    private val secure: SharedPreferences? get() = secureFor(app)

    private object SecureStore {
        @Volatile var owner: Context? = null
        @Volatile var store: SharedPreferences? = null
    }

    private fun secureFor(app: Context): SharedPreferences? {
        SecureStore.store?.takeIf { SecureStore.owner === app }?.let { return it }
        synchronized(SecureStore) {
            SecureStore.store?.takeIf { SecureStore.owner === app }?.let { return it }
            val s = try {
                val mk = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
                EncryptedSharedPreferences.create(
                    app, "secure", mk,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            } catch (e: Exception) {
                null   // not kept: tried again next time
            }
            if (s != null) { SecureStore.owner = app; SecureStore.store = s }
            return s
        }
    }

    val token: String get() = try { secure?.getString("token", "") ?: "" } catch (e: Exception) { "" }
    fun saveToken(v: String): Boolean =
        (try { secure?.edit()?.putString("token", v)?.commit() ?: false } catch (e: Exception) { false })
            .also { ok -> if (ok) loginState.edit().putBoolean("hasToken", v.isNotEmpty()).apply() }
    fun clearToken() {
        try { secure?.edit()?.remove("token")?.commit() } catch (e: Exception) { }
        loginState.edit().putBoolean("hasToken", false).apply()
        userName = ""
    }

    /** Where "a login is stored" is mirrored in plain form; its own file, never in a settings backup (another phone's login is not this one's). */
    private val loginState: SharedPreferences = app.getSharedPreferences("login_state", Context.MODE_PRIVATE)

    /**
     * Whether a login is stored, without unlocking the encrypted store (which can take seconds on a slow phone): for
     * screens that only show "logged in / not". Work that uses the token reads [token].
     */
    val loggedIn: Boolean get() {
        if (loginState.contains("hasToken")) return loginState.getBoolean("hasToken", false)
        // first time after an update: learn it once from the store
        return token.isNotEmpty().also { loginState.edit().putBoolean("hasToken", it).apply() }
    }
    /** When the notification list was last viewed (epoch seconds); newer records show a "new" dot. */
    var lastSeen: Long
        get() = health.getLong(lastSeenKey(), 0L)
        set(v) { health.edit().putLong(lastSeenKey(), v).apply() }
    /** Each account has its own (see [Work.ownKey]). */
    internal fun lastSeenKey(): String = Work.ownKey(app, health, "lastSeen")
    /** Name of the logged-in Spectrum user, shown at the bottom-left of the main screen. */
    var userName: String
        get() = health.getString("userName", "") ?: ""
        set(v) { health.edit().putString("userName", v).apply() }

    var site: String
        get() = siteUrl(sp.getString("site", null) ?: "")
        set(v) { sp.edit().putString("site", siteUrl(v)).apply() }

    /**
     * The Moodle address as typed ("elearning.usm.my", "http://…") made usable: https:// in front, no trailing
     * slash. Without a scheme the checks failed ("no protocol") and the login page crashed or loaded over http,
     * which Android blocks. Empty means the UM default.
     */
    private fun siteUrl(raw: String): String {
        val s = raw.trim().trimEnd('/').ifEmpty { return "https://spectrum.um.edu.my" }
        return "https://" + s.replace(SCHEME, "")
    }
    var quietStart: Int
        get() = sp.getInt("quietStart", 1)
        set(v) { sp.edit().putInt("quietStart", v).apply() }
    var quietEnd: Int
        get() = sp.getInt("quietEnd", 7)
        set(v) { sp.edit().putInt("quietEnd", v).apply() }
    /** The quiet hours switch; before there was one, two equal hours meant off. */
    var quietOn: Boolean
        get() = sp.getBoolean("quietOn", quietStart != quietEnd)
        set(v) { sp.edit().putBoolean("quietOn", v).apply() }
    /** Automatic checks go on through quiet hours, without sound or pop-up. */
    var checkAtNight: Boolean
        get() = sp.getBoolean("checkAtNight", false)
        set(v) { sp.edit().putBoolean("checkAtNight", v).apply() }
    /** Read lecturers' notes (Notes). Off keeps what you already chose. */
    var readNotes: Boolean
        get() = sp.getBoolean("readNotes", true)
        set(v) { sp.edit().putBoolean("readNotes", v).apply() }
    /** Minutes before a test a new one from a note reminds you (of [TEST_REMINDS]). */
    var testReminds: List<Int>
        get() = (sp.getString("testReminds", null) ?: "120,1440").split(",").mapNotNull { it.toIntOrNull() }.filter { it in TEST_REMINDS }
        set(v) { sp.edit().putString("testReminds", v.sorted().joinToString(",")).apply() }
    var summaryTime: String
        get() = sp.getString("summaryTime", "07:05") ?: ""
        set(v) { sp.edit().putString("summaryTime", v.trim()).apply() }
    var afternoonTime: String
        get() = sp.getString("afternoonTime", "14:00") ?: ""
        set(v) { sp.edit().putString("afternoonTime", v.trim()).apply() }
    /** The evening-before notice about lecturers' notes (Notes.evening); "" = off. */
    var eveningTime: String
        get() = sp.getString("eveningTime", "20:00") ?: ""
        set(v) { sp.edit().putString("eveningTime", v.trim()).apply() }
    var manualCourses: String
        get() = sp.getString("manualCourses", "") ?: ""
        set(v) { sp.edit().putString("manualCourses", v.trim()).apply() }
    /** Classes to ignore, e.g. "WIX1003@Mon" = the Monday WIX1003 class is another group. No @day = all days. */
    var skipClasses: String
        get() = sp.getString("skipClasses", "") ?: ""
        set(v) { sp.edit().putString("skipClasses", v.trim()).apply() }
    /** Which group's posts to keep. Empty = work it out from my classes; "off" = show everything; or e.g. "WIX1003:occ2, WIX1003:t3". */
    var myGroups: String
        get() = sp.getString("myGroups", "") ?: ""
        set(v) { sp.edit().putString("myGroups", v.trim()).apply() }
    val groupsOff: Boolean get() = myGroups.trim().equals("off", ignoreCase = true)
    var deadlineHours: String
        get() = sp.getString("deadlineHours", "24,3") ?: ""
        set(v) { sp.edit().putString("deadlineHours", v.trim()).apply() }
    /** Minutes between checks. Default and minimum 10 (new key, so old 15-minute settings reset to the new default). */
    var pollMinutes: Int
        get() = maxOf(10, sp.getInt("pollMin", 10))
        set(v) { sp.edit().putInt("pollMin", maxOf(10, v)).apply() }

    /** AI assistant (OpenAI-format provider, bring your own key). Empty key = AI off. */
    var aiKey: String
        get() = try { secure?.getString("aiKey", "") ?: "" } catch (e: Exception) { "" }
        set(v) { try { secure?.edit()?.putString("aiKey", v.trim())?.commit() } catch (e: Exception) { } }
    var aiBaseUrl: String
        get() = try { secure?.getString("aiBaseUrl", "") ?: "" } catch (e: Exception) { "" }.ifEmpty { "https://api.openai.com/v1" }
        set(v) { try { secure?.edit()?.putString("aiBaseUrl", v.trim())?.commit() } catch (e: Exception) { } }
    var aiModel: String
        get() = try { secure?.getString("aiModel", "") ?: "" } catch (e: Exception) { "" }.ifEmpty { "gpt-4o-mini" }
        set(v) { try { secure?.edit()?.putString("aiModel", v.trim())?.commit() } catch (e: Exception) { } }
    /** Oli's mic button (push to talk). Off hides it. */
    var voiceInput: Boolean
        get() = sp.getBoolean("voiceInput", true)
        set(v) { sp.edit().putBoolean("voiceInput", v).apply() }
    /** One-way sync of the user's events into the phone calendar. */
    var calendarSync: Boolean
        get() = sp.getBoolean("calendarSync", false)
        set(v) { sp.edit().putBoolean("calendarSync", v).apply() }
    /** Show the phone calendar's events in the app (read only), and which calendars (ids as text). */
    var phoneCalendarOn: Boolean
        get() = sp.getBoolean("phoneCalendarOn", false)
        set(v) { sp.edit().putBoolean("phoneCalendarOn", v).apply() }
    var phoneCalendars: Set<String>
        get() = sp.getStringSet("phoneCalendars", emptySet()) ?: emptySet()
        set(v) { sp.edit().putStringSet("phoneCalendars", v).apply() }
    var loginStartedAt: Long
        get() = sp.getLong("loginStartedAt", 0L)
        set(v) { sp.edit().putLong("loginStartedAt", v).apply() }
    /** Passport of the pending login attempt; the redirect's signature must match it. */
    var loginPassport: String
        get() = sp.getString("loginPassport", "") ?: ""
        set(v) { sp.edit().putString("loginPassport", v).apply() }

    val manualList: List<String>
        get() = manualCourses.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    val skipList: List<Pair<String, String>>
        get() = skipClasses.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.map {
            val parts = it.split("@", limit = 2)
            Pair(parts[0].trim(), parts.getOrElse(1) { "" }.trim().take(3))
        }
    val deadlineList: List<Int>
        get() = deadlineHours.split(",").mapNotNull { it.trim().toIntOrNull() }.sorted()

    // health: shown on the main screen so you can see whether checks are working
    var lastRun: String
        get() = health.getString("lastRun", "never") ?: "never"
        set(v) { health.edit().putString("lastRun", v).putLong("lastRunTs", System.currentTimeMillis() / 1000).apply() }
    val lastRunTs: Long
        get() = health.getLong("lastRunTs", 0L)
    var lastError: String
        get() = health.getString("lastError", "") ?: ""
        set(v) { health.edit().putString("lastError", v).apply() }
    var fails: Int
        get() = health.getInt("fails", 0)
        set(v) { health.edit().putInt("fails", v).apply() }
    var alerted: Boolean
        get() = health.getBoolean("alerted", false)
        set(v) { health.edit().putBoolean("alerted", v).apply() }

    /** Request codes of the class/daily alarms armed last time, comma-separated (so stale ones can be cancelled). */
    var classAlarmCodes: String
        get() = health.getString("classAlarmCodes", "") ?: ""
        set(v) { health.edit().putString("classAlarmCodes", v).apply() }
    /** One past the last event-reminder request code armed last time (codes start at 9000).
     *  Unset (builds before this was tracked): sweep a generous range once. */
    var eventAlarmEnd: Int
        get() = health.getInt("eventAlarmEnd", 9500)
        set(v) { health.edit().putInt("eventAlarmEnd", v).apply() }

    // ---------------- appearance / accessibility
    /** Theme override: 0 = follow phone, 1 = light, 2 = dark. */
    var themeMode: Int
        get() = sp.getInt("themeMode", 0)   // follows the phone unless you pick Light or Dark (light before 0.39.1)
        set(v) { sp.edit().putInt("themeMode", v).apply() }
    /** Text scale: 0 = normal (1.0), 1 = large (1.2), 2 = extra large (1.4). */
    var textScale: Int
        get() = sp.getInt("textScale", 0)
        set(v) { sp.edit().putInt("textScale", v).apply() }
    /** Umbrella reminder when rain is likely around your classes (Settings → Daily messages). */
    var umbrellaAlert: Boolean
        get() = sp.getBoolean("umbrellaAlert", true)
        set(v) { sp.edit().putBoolean("umbrellaAlert", v).apply() }
    /** A second alert when a class starts, reminding you to sign attendance (Settings → Classes); [ClassRemind] can say otherwise per class. */
    var attStartAlert: Boolean
        get() = sp.getBoolean("attStartAlert", true)
        set(v) { sp.edit().putBoolean("attStartAlert", v).apply() }
    /** Colour preset id (Palettes); an unknown one reads as Harbour. No picker yet. */
    var paletteId: String
        get() = sp.getString("paletteId", "") ?: ""
        set(v) { sp.edit().putString("paletteId", v).apply() }
    /** Higher-contrast text (darker greys / brighter accents). */
    var highContrast: Boolean
        get() = sp.getBoolean("highContrast", false)
        set(v) { sp.edit().putBoolean("highContrast", v).apply() }
    /** Bigger touch targets (56 dp instead of 48 dp). */
    var bigTouch: Boolean
        get() = sp.getBoolean("bigTouch", false)
        set(v) { sp.edit().putBoolean("bigTouch", v).apply() }

    /** versionCode of this installed build (to detect updates). */
    var buildVersionCode: Int
        get() = sp.getInt("buildVersionCode", 0)
        set(v) { sp.edit().putInt("buildVersionCode", v).apply() }
    /** Latest versionCode the user has already been notified about (remind once per version). */
    var updateSeenCode: Int
        get() = sp.getInt("updateSeenCode", 0)
        set(v) { sp.edit().putInt("updateSeenCode", v).apply() }
    /** versionCode whose What's new this phone has shown (Home's card after an update). */
    var whatsNewSeen: Int
        get() = sp.getInt("whatsNewSeen", 0)
        set(v) { sp.edit().putInt("whatsNewSeen", v).apply() }

    /** Show debug/system lines (Check OK, skipped-item notes) in the notification list. Default off. */
    var debugLog: Boolean
        get() = sp.getBoolean("debugLog", false)
        set(v) { sp.edit().putBoolean("debugLog", v).apply() }

    /** Occ confirmed by the user in the startup dialog (per course code). */
    fun occConfirmed(code: String): Boolean = sp.getBoolean("occconf:$code", false)
    fun setOccConfirmed(code: String, on: Boolean = true) {
        sp.edit().apply { if (on) putBoolean("occconf:$code", true) else remove("occconf:$code") }.apply()
    }

    /** An Occ just chosen that you have not checked on the Courses page yet ("Looks right" clears it). */
    fun occNeedsCheck(code: String): Boolean = sp.getBoolean("occcheck:" + code.uppercase(), false)
    fun setOccNeedsCheck(code: String, on: Boolean) {
        val k = "occcheck:" + code.uppercase()
        if (on) sp.edit().putBoolean(k, true).apply() else sp.edit().remove(k).apply()
    }
    /** Courses still waiting for that check. */
    fun occChecksPending(): List<String> =
        sp.all.keys.filter { it.startsWith("occcheck:") && sp.getBoolean(it, false) }.map { it.removePrefix("occcheck:") }

    /** Removes the labels the old hidden Attendance screen saved (attlabel:<course>); nothing read them (Q7). */
    fun dropOldAttendanceLabels() {
        val old = health.all.keys.filter { it.startsWith("attlabel:") }
        if (old.isNotEmpty()) health.edit().apply { old.forEach { remove(it) } }.apply()
    }
}
