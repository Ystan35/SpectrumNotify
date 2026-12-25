package my.spectrum.notify

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

/**
 * Optional AI fallback for Oli (bring your own key, any OpenAI-format provider, function calling).
 * Sent: the user's message, today's date, and what the app's read functions (AiTools) return when the AI calls them.
 * Never the login or any key. Blocking: call from a background thread.
 */
object Ai {
    /** [text] is the AI's final words; [proposals] are changes it suggested, each waiting for the user's Yes; [looked] the buttons of what it looked up. */
    class Outcome(val text: String, val proposals: List<Assistant.Reply>, val looked: List<Assistant.Action> = emptyList())

    /** One function call asked for by the model. */
    class Call(val id: String, val name: String, val args: String)

    const val MAX_ROUNDS = 4

    /** No new round starts after this long (each request also has its own 15 s timeout). */
    const val MAX_MS = 30_000L

    /** Null when the provider's status is fine. Redirects are not followed (the key would travel with them), so 3xx lands here. */
    fun statusProblem(code: Int): String? = if (code in 200..299) null else "The provider answered $code"

    /**
     * The provider's own reason for a refusal (": API key not valid…"), so a 401 or 403 says what to fix; "" when it gave
     * none. OpenAI-style {"error":{"message"}} and Google's [{"error":{…}}] both work. Never includes the key.
     */
    private fun providerSays(c: HttpURLConnection): String = try {
        val txt = c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty().trim()
        errorMessage(txt).let { if (it.isEmpty()) "" else ": " + it.take(200) }
    } catch (_: Exception) { "" }

    /** The "message" of an error body, or "". */
    internal fun errorMessage(body: String): String = try {
        val t = body.trim()
        val o = if (t.startsWith("[")) org.json.JSONArray(t).optJSONObject(0) else JSONObject(t)
        (o?.optJSONObject("error")?.optString("message") ?: o?.optString("message")).orEmpty().replace(Regex("""\s+"""), " ").trim()
    } catch (_: Exception) { "" }

    /** Cleartext is off in this app, and a key must never travel unencrypted. */
    fun httpsOnly(url: String) = url.trim().lowercase().startsWith("https://") && url.trim().length > 8

    /** The host a key is sent to, lower case; "" when the address cannot be read. */
    fun host(url: String): String = try { java.net.URI(url.trim()).host?.lowercase().orEmpty() } catch (e: Exception) { "" }

    /**
     * The saved key was given by the provider at [savedBase]: with a new endpoint on another host and no new key typed,
     * Save or Test would hand that key to someone else, so it must be typed again.
     */
    fun keyNeedsReentry(savedBase: String, newBase: String, typedKey: String, savedKey: String): Boolean =
        typedKey.isBlank() && savedKey.isNotEmpty() && host(savedBase) != host(newBase)

    private fun system(today: LocalDate) = "You are Oli, a short-spoken assistant for a university student. Today is $today. " +
        "Use the functions to look things up instead of guessing. To add a reminder, alarm or calendar entry, call the matching function: " +
        "it only proposes, and the student confirms. For any way to a place use plan_trip, and take station names and codes only from its answer. " +
        "Answer briefly in plain text."

    /** Tests only: answers in place of the provider; nothing is sent. */
    @androidx.annotation.VisibleForTesting @Volatile internal var postForTest: ((JSONObject) -> JSONObject)? = null

    /** POSTs one chat request; returns the first reply message. Throws IOException with a readable message. */
    private fun post(base: String, key: String, body: JSONObject): JSONObject {
        postForTest?.let { return it(body) }
        if (!httpsOnly(base)) throw IOException("The endpoint must start with https://")
        val c = URL(base.trim().trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false; c.requestMethod = "POST"; c.connectTimeout = 15000; c.readTimeout = 15000; c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            statusProblem(c.responseCode)?.let { throw IOException(it + providerSays(c)) }
            val txt = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        } catch (e: IOException) { throw e } catch (e: Exception) { throw IOException("Unexpected reply from the provider") } finally { c.disconnect() }
    }

    /** The words of a final reply; "" when there are none (content is null next to a refusal, for one). */
    fun answerText(message: JSONObject): String = message.str("content").trim()

    private fun msg(role: String, content: String) = JSONObject().put("role", role).put("content", content)

    /** A one-line request without tools: the check Settings → AI assistant runs before Save. */
    fun chat(base: String, key: String, model: String, system: String, user: String): String =
        post(base, key, JSONObject().put("model", model).put("messages", JSONArray().put(msg("system", system)).put(msg("user", user))))
            .str("content")

    /**
     * The function calls in a reply message (none: it is the final answer). Calls without a name are dropped.
     * str(), not optString(): Android's org.json turns a JSON null into the text "null".
     */
    fun toolCalls(message: JSONObject): List<Call> {
        val arr = message.optJSONArray("tool_calls") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val f = o.optJSONObject("function") ?: return@mapNotNull null
            f.str("name").takeIf { it.isNotEmpty() }?.let { Call(o.str("id"), it, f.str("arguments")) }
        }
    }

    /** An attendance link can sign for whoever has it, so it never leaves the phone. */
    private val SIGNING = Regex("""(?i)[^\s"'<>]*/mod/attendance/[^\s"'<>]*""")
    private fun noSigning(t: String) = SIGNING.replace(t, "(attendance link)")

    /**
     * Asks the AI, letting it call AiTools for at most [MAX_ROUNDS] rounds; each result goes back as a role=tool message.
     * Null when AI is off or the provider fails.
     */
    fun ask(ctx: Context, text: String, history: List<Pair<String, String>> = emptyList()): Outcome? {
        val p = Prefs(ctx)
        if (p.aiKey.isEmpty()) return null
        return try {
            val messages = JSONArray().put(msg("system", system(LocalDate.now(zone()))))
            // the chat so far (role, text), oldest first, so a follow-up has its context; the question itself goes last
            for ((role, t) in history) messages.put(msg(role, noSigning(t).take(1500)))
            messages.put(msg("user", noSigning(text)))
            val proposals = ArrayList<Assistant.Reply>()
            val looked = ArrayList<Assistant.Action>()
            val stop = System.currentTimeMillis() + MAX_MS
            repeat(MAX_ROUNDS) {
                if (System.currentTimeMillis() > stop) return@repeat
                val reply = post(p.aiBaseUrl, p.aiKey, JSONObject().put("model", p.aiModel).put("messages", messages).put("tools", AiTools.toolsJson()))
                val calls = toolCalls(reply)
                if (calls.isEmpty()) return Outcome(answerText(reply), proposals, looked)
                messages.put(reply)
                for (c in calls) {
                    val r = AiTools.call(ctx, c.name, c.args, proposals)
                    r.proposal?.let { proposals.add(it) }
                    looked.addAll(r.looked)
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", c.id).put("content", noSigning(r.text)))
                }
            }
            // still asking for functions after the last round: show what it proposed, if anything
            Outcome("", proposals, looked).takeIf { proposals.isNotEmpty() }
        } catch (e: Exception) { null }
    }
}
