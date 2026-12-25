package my.spectrum.notify

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class MoodleException(msg: String) : Exception(msg)

/** Something else answered (a proxy's error page, a cut-off body): Spectrum may still be doing what was asked. */
class BadReply(msg: String) : Exception(msg)

/** Minimal Moodle web-service client. The token never leaves the device except to your own Spectrum site. */
class Moodle(private val site: String, private val token: String, private val connectMs: Int = 20000, private val readMs: Int = 40000) {

    /** [write] marks a call that changes something: its body is streamed, so Android can't silently send it twice. */
    fun call(fn: String, params: Map<String, Any> = emptyMap(), write: Boolean = false): Any {
        val sb = StringBuilder()
        fun add(k: String, v: Any) {
            if (sb.isNotEmpty()) sb.append('&')
            sb.append(URLEncoder.encode(k, "UTF-8")).append('=').append(URLEncoder.encode(v.toString(), "UTF-8"))
        }
        add("wstoken", token)
        add("wsfunction", fn)
        add("moodlewsrestformat", "json")
        for ((k, v) in params) {
            if (v is List<*>) v.forEachIndexed { i, x -> add("$k[$i]", x ?: "") } else add(k, v)
        }
        val conn = URL("$site/webservice/rest/server.php").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val body = sb.toString().toByteArray()
            if (write) conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }?.trim().orEmpty()
            val data: Any = try {
                if (text.startsWith("[")) JSONArray(text) else JSONObject(text)
            } catch (_: JSONException) {
                throw BadReply("Spectrum answered HTTP ${conn.responseCode}")
            }
            if (data is JSONObject && data.has("exception")) {
                throw MoodleException("$fn: ${data.str("errorcode")}: ${data.str("message")}")
            }
            return data
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Puts [file] into your Spectrum draft area as [name] (webservice/upload.php), in draft area [itemid] (0 = a new
     * one). Returns Spectrum's details of the stored file, including the itemid to reuse for the next file and the
     * author it set. The token goes in the form body, not the address.
     */
    fun upload(file: File, name: String, itemid: Long = 0L): JSONArray {
        val boundary = "----SpectrumNotify" + System.nanoTime()
        fun part(k: String, v: String) = "--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n"
        val safe = name.replace("\"", "").replace("\r", "").replace("\n", "")
        val head = (part("token", token) + part("filearea", "draft") + part("itemid", itemid.toString()) + part("filepath", "/") +
            "--$boundary\r\nContent-Disposition: form-data; name=\"file_1\"; filename=\"$safe\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val conn = URL("$site/webservice/upload.php").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20000
            conn.readTimeout = 120000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setFixedLengthStreamingMode(head.size + file.length() + tail.size)
            conn.outputStream.use { o ->
                o.write(head)
                file.inputStream().use { it.copyTo(o, 64 * 1024) }
                o.write(tail)
            }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }?.trim().orEmpty()
            if (text.startsWith("[")) return JSONArray(text)
            val o = try { JSONObject(text) } catch (_: Exception) { throw MoodleException("upload: Spectrum answered HTTP ${conn.responseCode}") }
            throw MoodleException("upload: " + (o.str("error").ifEmpty { o.str("message") }.ifEmpty { o.str("errorcode") }.ifEmpty { "refused" }))
        } finally {
            conn.disconnect()
        }
    }

    fun obj(fn: String, params: Map<String, Any> = emptyMap()): JSONObject =
        call(fn, params) as? JSONObject ?: JSONObject()

    fun arr(fn: String, params: Map<String, Any> = emptyMap()): JSONArray =
        call(fn, params) as? JSONArray ?: JSONArray()
}
