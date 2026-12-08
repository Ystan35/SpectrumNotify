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
    /** [text] is the AI's final words; [proposals] are changes it suggested, each waiting for the user's Yes. */
    class Outcome(val text: String, val proposals: List<Assistant.Reply>)

    /** One function call asked for by the model. */
    class Call(val id: String, val name: String, val args: String)

    const val MAX_ROUNDS = 4

    /** No new round starts after this long (each request also has its own 15 s timeout). */
    const val MAX_MS = 30_000L

    /** Null when the provider's status is fine. Redirects are not followed (the key would travel with them), so 3xx lands here. */
    fun statusProblem(code: Int): String? = if (code in 200..299) null else "The provider answered $code"

    fun enabled(ctx: Context) = Prefs(ctx).aiKey.isNotEmpty()

    /** Cleartext is off in this app, and a key must never travel unencrypted. */
    fun httpsOnly(url: String) = url.trim().lowercase().startsWith("https://") && url.trim().length > 8

    private fun system(today: LocalDate) = "You are Oli, a short-spoken assistant for a university student. Today is $today. " +
        "Use the functions to look things up instead of guessing. To add a reminder, alarm or calendar entry, call the matching function: " +
        "it only proposes, and the student confirms. Answer briefly in plain text."

    /** POSTs one chat request; returns the first reply message. Throws IOException with a readable message. */
    private fun post(base: String, key: String, body: JSONObject): JSONObject {
        if (!httpsOnly(base)) throw IOException("The endpoint must start with https://")
        val c = URL(base.trim().trimEnd('/') + "/chat/completions").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false; c.requestMethod = "POST"; c.connectTimeout = 15000; c.readTimeout = 15000; c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            statusProblem(c.responseCode)?.let { throw IOException(it) }
            val txt = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        } catch (e: IOException) { throw e } catch (e: Exception) { throw IOException("Unexpected reply from the provider") } finally { c.disconnect() }
    }

    private fun msg(role: String, content: String) = JSONObject().put("role", role).put("content", content)

    /** A one-line request without tools: the Settings "Test connection". */
    fun chat(base: String, key: String, model: String, system: String, user: String): String =
        post(base, key, JSONObject().put("model", model).put("messages", JSONArray().put(msg("system", system)).put(msg("user", user))))
            .optString("content")

    /** The function calls in a reply message (none: it is the final answer). Calls without a name are dropped. */
    fun toolCalls(message: JSONObject): List<Call> {
        val arr = message.optJSONArray("tool_calls") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val f = o.optJSONObject("function") ?: return@mapNotNull null
            f.optString("name").takeIf { it.isNotEmpty() }?.let { Call(o.optString("id"), it, f.optString("arguments")) }
        }
    }

    /**
     * Asks the AI, letting it call AiTools for at most [MAX_ROUNDS] rounds; each result goes back as a role=tool message.
     * Null when AI is off or the provider fails.
     */
    fun ask(ctx: Context, text: String): Outcome? {
        val p = Prefs(ctx)
        if (p.aiKey.isEmpty()) return null
        return try {
            val messages = JSONArray().put(msg("system", system(LocalDate.now(zone())))).put(msg("user", text))
            val proposals = ArrayList<Assistant.Reply>()
            val stop = System.currentTimeMillis() + MAX_MS
            repeat(MAX_ROUNDS) {
                if (System.currentTimeMillis() > stop) return@repeat
                val reply = post(p.aiBaseUrl, p.aiKey, JSONObject().put("model", p.aiModel).put("messages", messages).put("tools", AiTools.toolsJson()))
                val calls = toolCalls(reply)
                if (calls.isEmpty()) return Outcome(reply.optString("content").trim(), proposals)
                messages.put(reply)
                for (c in calls) {
                    val r = AiTools.call(ctx, c.name, c.args, proposals)
                    r.proposal?.let { proposals.add(it) }
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", c.id).put("content", r.text))
                }
            }
            // still asking for functions after the last round: show what it proposed, if anything
            Outcome("", proposals).takeIf { proposals.isNotEmpty() }
        } catch (e: Exception) { null }
    }
}
