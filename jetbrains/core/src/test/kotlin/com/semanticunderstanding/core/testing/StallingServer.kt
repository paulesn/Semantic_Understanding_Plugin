package com.semanticunderstanding.core.testing

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Local server that accepts a request but never completes its answer.
 *
 * @param partialAnswer What it sends before it stalls.
 */
class StallingServer(partialAnswer: String = "") : AutoCloseable {

    private val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val request = CountDownLatch(1)
    private val disconnection = CountDownLatch(1)

    /** Root URL of the server, without a trailing slash. */
    val url: String = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true, name = "StallingServer") {
            runCatching { socket.accept().use { serve(it, partialAnswer) } }
        }
    }

    /** Whether a request has arrived. */
    val hasRequest: Boolean get() = request.count == 0L

    /** Whether the client has closed its connection. */
    val isDisconnected: Boolean get() = disconnection.count == 0L

    /** Waits for a request. */
    fun awaitRequest(): Boolean = request.await(10, TimeUnit.SECONDS)

    /** Waits until the client has closed its connection. */
    fun awaitDisconnection(millis: Long): Boolean = disconnection.await(millis, TimeUnit.MILLISECONDS)

    override fun close() = socket.close()

    private fun serve(client: Socket, partialAnswer: String) {
        val buffer = ByteArray(1 shl 16)
        client.getInputStream().read(buffer)
        client.getOutputStream().run {
            write(partialAnswer.toByteArray(StandardCharsets.UTF_8))
            flush()
        }
        request.countDown()
        // Fails if the client resets the connection and returns a negative number if it closes it
        while (runCatching { client.getInputStream().read(buffer) }.getOrDefault(-1) >= 0) Unit
        disconnection.countDown()
    }

    companion object {
        /** Headers and the beginning of a body that is announced to be longer. */
        const val PARTIAL_BODY =
            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1000\r\n\r\n{\"choices\":"
    }
}
