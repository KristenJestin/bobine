package org.bobine.app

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
 * ```
 * FakeServer(mapOf("/System/Info/Public" to """{"ServerName":"Invented"}""")).use { server -> … }
 * ```
 */
class FakeServer(private val routes: Map<String, String>) : AutoCloseable {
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
                        val path = line.split(" ").getOrNull(1)?.substringBefore('?')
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

    override fun close() = socket.close()
}
