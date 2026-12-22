package org.bobine.app

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.URLDecoder
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ServerSocketFactory
import javax.net.ssl.SSLContext
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A fake media server inside the emulator test, for the tests of the server's screens (#147 to
 * #149): it answers each request with what is given for its path (a `String` as JSON, a
 * `ByteArray` as a PNG image), `404` otherwise, and keeps the request lines it was sent (never a
 * body: a sign-in's holds the password). Invented titles only, never a real server. The app
 * reaches it at [address].
 *
 * A route may also name query parameters its request must carry, `/Items?ParentId=1111&SearchTerm=*`
 * (`*`: any value; names in any case): the route that names the most of them wins.
 *
 * A route given as a function is asked at each request, so a test can change what the server says
 * (or make it wait) as it goes; it may answer a [Status] for a refusal (`Status(401)`: the token
 * was revoked), or null for a `404`.
 *
 * [files] are served by path as a media server streams a film: whole, or from the byte a `Range`
 * asks for. The bodies of the playback reports (`/Sessions/Playing…`) are kept in [reports], and
 * whether each request for a file carried the token in its `Authorization` header in [streamed]
 * (a `HEAD`, which reads none of it, left out).
 *
 * With [tls], it answers over https as `localhost`, with the certificate [tls] holds; a client
 * that refuses it is counted in [refused].
 *
 * [moved] paths answer a redirect to their address, whatever the method, as a proxy in front of
 * the server; [heard] keeps, for every request, the host it named and whether it carried the token.
 *
 * ```
 * FakeServer(mapOf("/System/Info/Public" to """{"ServerName":"Invented"}""")).use { server -> … }
 * ```
 */
class FakeServer(
    private val routes: Map<String, Any>,
    private val files: Map<String, File> = emptyMap(),
    /** The token a request for a file must carry in its header. */
    private val token: String? = null,
    private val tls: SSLContext? = null,
    /** The port to answer on: any free one by default; a closed server's, to bring it back. */
    port: Int = 0,
    /** A path, and where a redirect sends its request (`302`, `Location`). */
    private val moved: Map<String, String> = emptyMap(),
) : AutoCloseable {
    private val socket: ServerSocket = (tls?.serverSocketFactory ?: ServerSocketFactory.getDefault())
        .createServerSocket(port, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))

    /** The port it answers on. */
    val port: Int get() = socket.localPort
    val address: String get() = if (tls != null) "https://localhost:${socket.localPort}" else "http://127.0.0.1:${socket.localPort}"

    /** The connections whose client refused the server's certificate, or broke off before a request. */
    val refused = AtomicInteger()

    /** Every connection a client opened, a refused one included. */
    val connections = AtomicInteger()
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** The playback reports, in order: their path and their JSON body. */
    val reports: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

    /** For each request for a file: whether its `Authorization` header carried the token. */
    val streamed: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())

    /** Every request: its line, the host it named (`Host`), and whether it carried the token. */
    val heard: MutableList<Heard> = Collections.synchronizedList(mutableListOf())

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (closed: IOException) {
                    return@thread
                }
                connections.incrementAndGet()
                thread(isDaemon = true) {
                    try {
                        answer(client)
                    } catch (broken: IOException) {
                        // A handshake refused (over https), or a client gone: never the test's end.
                        refused.incrementAndGet()
                    }
                }
            }
        }
    }

    /** Reads one request of [client] and answers it. */
    private fun answer(client: Socket) {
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
            // A body sent in chunks: each one's size in hex, a line, then its bytes.
            if (head.any { h -> h.startsWith("Transfer-Encoding:", ignoreCase = true) && h.contains("chunked", ignoreCase = true) }) {
                while (true) {
                    val size = reader.readLine()?.trim()?.substringBefore(';')?.toIntOrNull(16) ?: break
                    if (size == 0) {
                        reader.readLine()
                        break
                    }
                    val chunk = CharArray(size)
                    var got = 0
                    while (got < size) {
                        val read = reader.read(chunk, got, size - got)
                        if (read < 0) break
                        got += read
                    }
                    kept.append(chunk, 0, got)
                    reader.readLine()
                }
            }
            val line = head.firstOrNull() ?: return@use
            requests += line
            val path = line.split(" ").getOrNull(1)?.substringBefore('?')
            if (path != null && path.startsWith("/Sessions/Playing")) reports += path to kept.toString()
            val authorization = head.firstOrNull { h -> h.startsWith("Authorization:", ignoreCase = true) }
            val tokened = token != null && authorization?.contains("Token=\"$token\"") == true
            val host = head.firstOrNull { h -> h.startsWith("Host:", ignoreCase = true) }?.substringAfter(':')?.trim().orEmpty()
            heard += Heard(line, host, tokened)
            val elsewhere = moved[path]
            if (elsewhere != null) {
                it.getOutputStream().apply {
                    write("HTTP/1.1 302 Found\r\nLocation: $elsewhere\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    flush()
                }
                return@use
            }
            val file = files[path]
            if (file != null) {
                // A HEAD asks where the file is, never for it: the core asks it without the token.
                val asking = line.startsWith("HEAD ")
                if (!asking) streamed += tokened
                serve(file, head, it.getOutputStream(), body = !asking)
                return@use
            }
            val found = route(line.split(" ").getOrNull(1).orEmpty())
            val body = if (found is Function0<*>) found() else found
            val status = when (body) {
                null -> "404 Not Found"
                is Status -> "${body.code} Refused"
                else -> "200 OK"
            }
            val bytes = when (body) {
                is ByteArray -> body
                null, is Status -> ByteArray(0)
                else -> body.toString().toByteArray()
            }
            val type = if (body is ByteArray) "image/png" else "application/json"
            it.getOutputStream().apply {
                write(
                    "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray(),
                )
                write(bytes)
                flush()
            }
        }
    }

    /** [file] whole, or from the byte its `Range` asks for. */
    private fun serve(file: File, head: List<String>, out: java.io.OutputStream, body: Boolean = true) {
        val size = file.length()
        val from = head.firstOrNull { it.startsWith("Range:", ignoreCase = true) }
            ?.substringAfter("bytes=")?.substringBefore('-')?.trim()?.toLongOrNull()
            ?.coerceIn(0, size)
        val status = if (from == null) "200 OK" else "206 Partial Content"
        val start = from ?: 0
        val range = if (from == null) "" else "Content-Range: bytes $start-${size - 1}/$size\r\n"
        // A conversion's playlist and segments, and a subtitle file, as Jellyfin types them.
        val type = when (file.extension) {
            "m3u8" -> "application/vnd.apple.mpegurl"
            "ts" -> "video/mp2t"
            "srt" -> "application/x-subrip"
            else -> "video/x-matroska"
        }
        try {
            out.write(
                ("HTTP/1.1 $status\r\nContent-Type: $type\r\nAccept-Ranges: bytes\r\n$range" +
                    "Content-Length: ${size - start}\r\nConnection: close\r\n\r\n").toByteArray(),
            )
            if (body) {
                file.inputStream().use { input ->
                    input.skip(start)
                    input.copyTo(out)
                }
            }
            out.flush()
        } catch (gone: IOException) {
            // mpv closed the connection to read from elsewhere in the file.
        }
    }

    /** What answers [target] (a path and its query): the route of its path that names the most of its parameters. */
    private fun route(target: String): Any? {
        val path = target.substringBefore('?')
        val query = parameters(target.substringAfter('?', ""))
        return routes.entries
            .mapNotNull { (key, body) ->
                if (key.substringBefore('?') != path) return@mapNotNull null
                val wanted = parameters(key.substringAfter('?', ""))
                val met = wanted.all { (name, value) -> query[name]?.let { value == "*" || it == value } == true }
                if (met) wanted.size to body else null
            }
            .maxByOrNull { it.first }
            ?.second
    }

    private fun parameters(query: String): Map<String, String> = query.split('&').filter { it.isNotEmpty() }.associate { pair ->
        URLDecoder.decode(pair.substringBefore('='), "UTF-8").lowercase() to URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
    }

    override fun close() = socket.close()
}

/** An answer with no body and this status: `Status(401)`, the token refused. */
data class Status(val code: Int)

/** A request as the server heard it: its line, the host it named, whether it carried the token. */
data class Heard(val line: String, val host: String, val token: Boolean)
