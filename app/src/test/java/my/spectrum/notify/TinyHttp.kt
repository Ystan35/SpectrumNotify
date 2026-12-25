package my.spectrum.notify

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import kotlin.concurrent.thread

/**
 * A very small HTTP server for tests, on 127.0.0.1 only. The JDK's own com.sun.net.httpserver is not on an Android
 * unit test's classpath, so this reads one request per connection (bodies need a Content-Length), hands the path's
 * handler the body and the request target, and answers 200 with whatever the handler returns.
 */
class TinyHttp {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val routes = HashMap<String, (body: ByteArray, target: String) -> ByteArray>()
    @Volatile private var running = true
    val port: Int get() = socket.localPort

    /** An answer with its own status and extra header lines, each ending in CRLF. */
    class Reply(val status: String, val body: ByteArray = ByteArray(0), val headers: String = "")
    private val replies = HashMap<String, (headers: Map<String, String>) -> Reply>()

    /** Like [route], for a test that reads the request headers (names in lower case) or sets the status. */
    fun reply(path: String, handler: (headers: Map<String, String>) -> Reply) { replies[path] = handler }

    fun route(path: String, handler: (body: ByteArray, target: String) -> ByteArray) { routes[path] = handler }

    fun start() {
        thread(isDaemon = true, name = "tiny-http") {
            while (running) {
                val s = try { socket.accept() } catch (e: SocketException) { break }
                thread(isDaemon = true) {
                    s.use { c ->
                        val input = BufferedInputStream(c.getInputStream())
                        val requestLine = line(input) ?: return@use
                        var length = 0
                        val headers = HashMap<String, String>()
                        while (true) {
                            val h = line(input) ?: break
                            if (h.isEmpty()) break
                            headers[h.substringBefore(':').trim().lowercase()] = h.substringAfter(':').trim()
                            if (h.startsWith("Content-Length:", ignoreCase = true)) length = h.substringAfter(':').trim().toInt()
                        }
                        val body = ByteArray(length)
                        var read = 0
                        while (read < length) {
                            val n = input.read(body, read, length - read)
                            if (n < 0) break
                            read += n
                        }
                        val target = requestLine.split(' ').getOrElse(1) { "/" }
                        val path = target.substringBefore('?')
                        val handler = routes[path]
                        val answer = replies[path]?.invoke(headers)
                            ?: if (handler == null) Reply("404 Not Found") else Reply("200 OK", handler(body, target))
                        val out = answer.body
                        val os = c.getOutputStream()
                        os.write(("HTTP/1.1 ${answer.status}\r\n${answer.headers}Content-Type: application/json\r\nContent-Length: ${out.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                        os.write(out)
                        os.flush()
                    }
                }
            }
        }
    }

    fun stop() { running = false; socket.close() }

    private fun line(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) return buf.toString("ISO-8859-1").trimEnd('\r')
            buf.write(b)
        }
    }
}
