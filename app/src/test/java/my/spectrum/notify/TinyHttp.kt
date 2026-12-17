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
                        while (true) {
                            val h = line(input) ?: break
                            if (h.isEmpty()) break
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
                        val handler = routes[target.substringBefore('?')]
                        val (status, out) = if (handler == null) "404 Not Found" to ByteArray(0) else "200 OK" to handler(body, target)
                        val os = c.getOutputStream()
                        os.write(("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\n" +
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
