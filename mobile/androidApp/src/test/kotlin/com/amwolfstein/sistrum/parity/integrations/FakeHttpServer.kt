package com.amwolfstein.sistrum.parity.integrations

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

internal class FakeHttpServer : AutoCloseable {
    data class Request(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
        val body: String,
    )

    data class Response(
        val status: Int = 200,
        val body: String = "{}",
        val headers: Map<String, String> = emptyMap(),
        val truncate: Boolean = false,
    )

    val requests = CopyOnWriteArrayList<Request>()

    @Volatile var responder: (Request) -> Response = { Response() }
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/") { exchange -> handle(exchange) }
            start()
        }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    private fun handle(exchange: HttpExchange) {
        val request =
            Request(
                method = exchange.requestMethod,
                path = exchange.requestURI.path,
                query = exchange.requestURI.rawQuery.orEmpty(),
                headers = exchange.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") },
                body = exchange.requestBody.bufferedReader().use { it.readText() },
            )
        requests += request
        val response =
            runCatching { responder(request) }.getOrElse {
                Response(500, """{"error":"fake server failure"}""")
            }
        response.headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        val bytes = response.body.toByteArray()
        val declared = if (response.truncate) bytes.size.toLong() + 64 else bytes.size.toLong()
        exchange.sendResponseHeaders(response.status, declared)
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() {
        server.stop(0)
    }
}
