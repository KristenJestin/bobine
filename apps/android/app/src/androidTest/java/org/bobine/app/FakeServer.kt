package org.bobine.app

import java.io.IOException
import java.net.InetAddress
import java.net.URLDecoder
import java.net.ServerSocket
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
 * ```
 * FakeServer(mapOf("/System/Info/Public" to """{"ServerName":"Invented"}""")).use { server -> … }
 * ```
 */
class FakeServer(private val routes: Map<String, Any>) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val address: String get() = "http://127.0.0.1:${socket.localPort}"
    val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())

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
                        while (left > 0) {
                            val read = reader.read(sink, 0, minOf(left, sink.size))
                            if (read < 0) break
                            left -= read
                        }
                        val line = head.firstOrNull() ?: return@use
                        requests += line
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
            }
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
