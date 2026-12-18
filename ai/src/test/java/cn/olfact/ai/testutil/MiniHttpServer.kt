package cn.olfact.ai.testutil

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** Minimal loopback HTTP/1.1 server for AI wire tests; no jdk.httpserver module dependency. */
class MiniHttpServer(private val handler: (Request) -> Response) : Closeable {

    data class Request(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    )

    data class Response(
        val code: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
    )

    private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    val port: Int get() = serverSocket.localPort
    val baseUrl: String get() = "http://127.0.0.1:$port"

    fun start(): MiniHttpServer {
        Thread({
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: IOException) {
                    break
                }
                runCatching { handle(socket) }
            }
        }, "ai-mini-http").apply {
            isDaemon = true
            start()
        }
        return this
    }

    override fun close() {
        runCatching { serverSocket.close() }
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = readHeaders(input) ?: return
            val lines = String(headerBytes, Charsets.ISO_8859_1).split("\r\n").filter { it.isNotEmpty() }
            val parts = lines.firstOrNull()?.split(" ") ?: return
            if (parts.size < 2) return
            val headers = lines.drop(1)
                .filter { it.contains(':') }
                .associate {
                    it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
                }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (length > 0) input.readNBytes(length) else ByteArray(0)
            val request = Request(parts[0], parts[1], headers, body)

            val response = handler(request)
            val out = s.getOutputStream()
            val head = StringBuilder()
                .append("HTTP/1.1 ").append(response.code).append(' ').append(reason(response.code)).append("\r\n")
                .append("Content-Length: ").append(response.body.size).append("\r\n")
                .append("Connection: close\r\n")
            response.headers.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
            head.append("\r\n")
            out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            if (response.body.isNotEmpty()) out.write(response.body)
            out.flush()
        }
    }

    private fun reason(code: Int): String = when (code) {
        200 -> "OK"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> "Response"
    }

    private fun readHeaders(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream(512)
        val tail = IntArray(4) { -1 }
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toByteArray()
            buffer.write(b)
            tail[0] = tail[1]; tail[1] = tail[2]; tail[2] = tail[3]; tail[3] = b
            if (tail[0] == '\r'.code && tail[1] == '\n'.code && tail[2] == '\r'.code && tail[3] == '\n'.code) {
                return buffer.toByteArray()
            }
            if (buffer.size() > 64 * 1024) return null
        }
    }
}
