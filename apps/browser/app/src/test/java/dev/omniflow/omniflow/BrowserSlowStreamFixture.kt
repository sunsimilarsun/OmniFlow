package dev.omniflow.omniflow

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** A deliberately tiny HTTP/1.1 fixture for measuring writes until client cancellation.
 * MockWebServer handles the regular HTTP cases; its declared body length is not a
 * measurement of bytes actually written to the socket, so this one case counts writes.
 */
internal class BrowserSlowStreamFixture(prefix: ByteArray) : Closeable {
    private val listener = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    private val body = ByteArray(4 * 1024 * 1024).also { prefix.copyInto(it) }
    @Volatile private var closed = false
    @Volatile private var current: Socket? = null
    val bytesSent = AtomicInteger()
    val streamClosed = CountDownLatch(1)
    val origin = "http://127.0.0.1:${listener.localPort}"
    private val worker = Thread({
        while (!closed) {
            val socket = try { listener.accept() } catch (_: IOException) { break }
            current = socket
            if (closed) { socket.close(); break }
            socket.use { client ->
                var get = false
                try {
                    client.soTimeout = 5000
                    val input = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val method = input.readLine()?.substringBefore(' ')
                    get = method == "GET"
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val output = client.getOutputStream()
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    output.flush()
                    if (get) for (offset in body.indices step 4096) {
                        val count = minOf(4096, body.size - offset)
                        output.write(body, offset, count)
                        output.flush()
                        bytesSent.addAndGet(count)
                        Thread.sleep(5)
                    }
                } catch (_: IOException) {
                    // Cancellation is observed independently of the client's byte counter.
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    if (get) streamClosed.countDown()
                }
            }
            current = null
        }
    }, "browser-slow-stream-fixture").apply { isDaemon = true; start() }

    override fun close() {
        closed = true
        listener.close()
        current?.close()
        worker.interrupt()
        worker.join(1000)
    }
}
