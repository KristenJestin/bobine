package org.bobine.app

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A fake media server inside the emulator test, for the tests of the server's screens (#147 to
 * #149): it answers each request with the JSON given for its path, `404` otherwise, and keeps the
 * request lines it was sent (never a body: a sign-in's holds the password). Invented titles only,
 * never a real server. The app reaches it at [address].
 *
 * [files] are served by path as a media server streams a film: whole, or from the byte a `Range`
 * asks for. The bodies of the playback reports (`/Sessions/Playing…`) are kept in [reports], and
 * whether each request for a file carried the token in its `Authorization` header in [streamed].
 *
 * ```
 * FakeServer(mapOf("/System/Info/Public" to """{"ServerName":"Invented"}""")).use { server -> … }
 * ```
 */
class FakeServer(
    private val routes: Map<String, String>,
    private val files: Map<String, File> = emptyMap(),
    /** The token a request for a file must carry in its header. */
    private val token: String? = null,
) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val address: String get() = "http://127.0.0.1:${socket.localPort}"
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The playback reports, in order: their path and their JSON body. */
    val reports: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

    /** For each request for a file: whether its `Authorization` header carried the token. */
    val streamed: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (closed: IOException) {
                    return@thread
                }
                thread(isDaemon = true) {
                    client.use {
                        val reader = it.getInputStream().bufferedReader()
                        val head = generateSequence { reader.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList()
                        // A request's body (a sign-in's, with its password) is read to its end and
                        // kept nowhere: a socket closed on unread bytes resets the connection.
                        val length = head.firstNotNullOfOrNull { header ->
                            header.takeIf { h -> h.startsWith("Content-Length:", ignoreCase = true) }
                                ?.substringAfter(':')?.trim()?.toIntOrNull()
                        } ?: 0
                        var left = length
                        val sink = CharArray(1024)
                        val kept = StringBuilder()
                        while (left > 0) {
                            val read = reader.read(sink, 0, minOf(left, sink.size))
                            if (read < 0) break
                            left -= read
                            kept.append(sink, 0, read)
                        }
                        val line = head.firstOrNull() ?: return@use
                        requests += line
                        val path = line.split(" ").getOrNull(1)?.substringBefore('?')
                        if (path != null && path.startsWith("/Sessions/Playing")) reports += path to kept.toString()
                        val file = files[path]
                        if (file != null) {
                            val authorization = head.firstOrNull { h -> h.startsWith("Authorization:", ignoreCase = true) }
                            streamed += token != null && authorization?.contains("Token=\"$token\"") == true
                            serve(file, head, it.getOutputStream())
                            return@use
                        }
                        val body = routes[path]
                        val status = if (body == null) "404 Not Found" else "200 OK"
                        val bytes = (body ?: "").toByteArray()
                        it.getOutputStream().apply {
                            write(
                                "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                    .toByteArray(),
                            )
                            write(bytes)
                            flush()
                        }
                    }
                }
            }
        }
    }

    /** [file] whole, or from the byte its `Range` asks for. */
    private fun serve(file: File, head: List<String>, out: java.io.OutputStream) {
        val size = file.length()
        val from = head.firstOrNull { it.startsWith("Range:", ignoreCase = true) }
            ?.substringAfter("bytes=")?.substringBefore('-')?.trim()?.toLongOrNull()
            ?.coerceIn(0, size)
        val status = if (from == null) "200 OK" else "206 Partial Content"
        val start = from ?: 0
        val range = if (from == null) "" else "Content-Range: bytes $start-${size - 1}/$size\r\n"
        try {
            out.write(
                ("HTTP/1.1 $status\r\nContent-Type: video/x-matroska\r\nAccept-Ranges: bytes\r\n$range" +
                    "Content-Length: ${size - start}\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            file.inputStream().use { input ->
                input.skip(start)
                input.copyTo(out)
            }
            out.flush()
        } catch (gone: IOException) {
            // mpv closed the connection to read from elsewhere in the file.
        }
    }

    override fun close() = socket.close()
}
