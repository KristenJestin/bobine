package org.bobine.app

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * A fake media server inside the emulator test, for the tests of the server's screens (#147 to
 * #149): it answers each `GET` with the JSON given for its path, `404` otherwise, and keeps the
 * request lines it was sent. Invented titles only, never a real server. The app reaches it at
 * [address].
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
                        val head = it.getInputStream().bufferedReader().let { reader ->
                            generateSequence { reader.readLine() }.takeWhile { line -> line.isNotEmpty() }.toList()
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
