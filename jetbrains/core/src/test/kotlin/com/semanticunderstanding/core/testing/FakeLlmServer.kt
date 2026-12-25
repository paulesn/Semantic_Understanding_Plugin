package com.semanticunderstanding.core.testing

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * HTTP request received by [FakeLlmServer].
 */
class RecordedRequest(
    val method: String,
    val path: String,
    private val query: String?,
    private val headers: Map<String, List<String>>,
    val body: String,
) {
    /** Returns the first value of header [name], ignoring case. */
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    /** Returns the decoded query parameter [name]. */
    fun query(name: String): String? = query.orEmpty().split('&')
        .firstOrNull { it.substringBefore('=') == name }
        ?.let { URLDecoder.decode(it.substringAfter('='), StandardCharsets.UTF_8) }
}

/**
 * Local HTTP server standing in for an LLM provider. Paths without a registered reply answer with HTTP 404.
 */
class FakeLlmServer : AutoCloseable {

    private val handlers = ConcurrentHashMap<String, (RecordedRequest) -> Pair<Int, String>>()
    private val executor: ExecutorService = Executors.newCachedThreadPool { Thread(it, "FakeLlmServer").apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        executor = this@FakeLlmServer.executor
        createContext("/") { it.use(::respond) }
        start()
    }

    /** Requests received so far, in order. */
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** Root URL of the server, without a trailing slash. */
    val url: String = "http://127.0.0.1:${server.address.port}"

    /** Answers requests to [path] with [body]. */
    fun reply(path: String, body: String, status: Int = 200) = handle(path) { status to body }

    /** Answers requests to [path] with the status and body computed by [handler]. */
    fun handle(path: String, handler: (RecordedRequest) -> Pair<Int, String>) {
        handlers[path] = handler
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun respond(exchange: HttpExchange) {
        val request = RecordedRequest(
            method = exchange.requestMethod,
            path = exchange.requestURI.path,
            query = exchange.requestURI.rawQuery,
            headers = exchange.requestHeaders.toMap(),
            body = exchange.requestBody.readAllBytes().toString(StandardCharsets.UTF_8),
        )
        requests += request
        val (status, body) = handlers[request.path]?.invoke(request) ?: (404 to """{"error":"unknown path"}""")
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.write(bytes)
    }

    private inline fun HttpExchange.use(block: (HttpExchange) -> Unit) = try {
        block(this)
    } finally {
        close()
    }
}
