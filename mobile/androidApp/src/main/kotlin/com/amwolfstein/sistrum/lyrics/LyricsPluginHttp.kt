package com.amwolfstein.sistrum.lyrics

import okhttp3.Call
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class PluginHttpResponse(
    val status: Int,
    val body: ByteArray,
)

internal enum class PluginHttpMethod { GET, POST, PUT, PATCH, DELETE }

/** Exact-host allowlist plus HTTPS and rate-limit policy, checked again on every redirect hop. */
internal class PluginHttpPolicy(
    val allowedHosts: Set<String>,
    val requireHttps: Boolean = false,
    val rateLimits: Map<String, Long> = emptyMap(),
    val providerID: String = "",
    val rateLimiter: PluginRateLimiter? = null,
    /** Loopback transport tests only; plugin URLs never carry a port. */
    val allowPort: Boolean = false,
) {
    fun check(value: URI): URI = checkPluginUri(value.toString(), allowedHosts, requireHttps, allowPort)

    fun admit(
        uri: URI,
        control: PluginCallControl,
    ) {
        val host = uri.host.lowercase()
        val interval = rateLimits.entries.firstOrNull { it.key.equals(host, ignoreCase = true) }?.value ?: return
        rateLimiter?.wait(providerID, host, interval, control)
    }
}

/** Shared per provider and normalized host across provider loads and every redirect hop. */
internal class PluginRateLimiter {
    private val nextStarts = mutableMapOf<Pair<String, String>, Long>()

    fun wait(
        providerID: String,
        host: String,
        intervalMillis: Long,
        control: PluginCallControl,
    ) {
        if (intervalMillis <= 0) return
        val key = providerID to host.lowercase()
        val interval = TimeUnit.MILLISECONDS.toNanos(intervalMillis)
        while (true) {
            val waitUntil =
                synchronized(nextStarts) {
                    val now = System.nanoTime()
                    val next = nextStarts[key] ?: now
                    if (next >= control.deadline) {
                        throw LyricsPluginException("Rate limit wait exceeds HTTP timeout")
                    }
                    if (next <= now) {
                        nextStarts[key] = now + interval
                        return
                    }
                    next
                }
            // Wait outside the shared lock so another provider or host is not delayed.
            while (true) {
                val remaining = waitUntil - System.nanoTime()
                if (remaining <= 0) break
                require(!control.shouldStop()) { "Plugin HTTP timed out" }
                val sleep = minOf(remaining, TimeUnit.MILLISECONDS.toNanos(20))
                try {
                    Thread.sleep(TimeUnit.NANOSECONDS.toMillis(sleep).coerceAtLeast(1))
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw LyricsPluginException("Plugin rate limit wait interrupted")
                }
            }
            require(!control.shouldStop()) { "Plugin HTTP timed out" }
        }
    }
}

internal fun interface PluginHttp {
    fun request(
        method: PluginHttpMethod,
        uri: URI,
        body: ByteArray?,
        headers: Map<String, String>,
        policy: PluginHttpPolicy,
        control: PluginCallControl,
    ): PluginHttpResponse
}

internal fun checkPluginUri(
    value: String,
    allowedHosts: Set<String>,
    requireHttps: Boolean = false,
    allowPort: Boolean = false,
): URI {
    val uri = URI(value)
    require(
        uri.scheme in listOf("http", "https") && (!requireHttps || uri.scheme == "https") &&
            allowedHosts.any { it.equals(uri.host, ignoreCase = true) } &&
            uri.rawUserInfo == null && (uri.port == -1 || allowPort) &&
            (allowPort || uri.rawAuthority == uri.host),
    ) { "Plugin HTTP URL is not allowed" }
    return uri
}

internal class PluginCallControl(
    timeoutMillis: Long,
) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    private val cancelled = AtomicBoolean()
    private val active = AtomicReference<Call?>()
    private val activeSocket = AtomicReference<java.net.Socket?>()

    fun shouldStop(): Boolean = cancelled.get() || System.nanoTime() >= deadline

    fun cancel() {
        cancelled.set(true)
        active.getAndSet(null)?.cancel()
        // Closing the socket also unblocks a write that a server stopped reading.
        activeSocket.getAndSet(null)?.let { runCatching { it.close() } }
    }

    fun attach(call: Call) {
        active.set(call)
        if (shouldStop()) throw LyricsPluginException("Plugin HTTP interrupted")
    }

    fun detach(call: Call) {
        active.compareAndSet(call, null)
    }

    fun attachSocket(socket: java.net.Socket) {
        activeSocket.set(socket)
        if (shouldStop()) {
            runCatching { socket.close() }
            throw LyricsPluginException("Plugin HTTP interrupted")
        }
    }

    fun detachSocket(socket: java.net.Socket) {
        activeSocket.compareAndSet(socket, null)
    }
}

internal object OkHttpPluginHttp : PluginHttp {
    private val client =
        OkHttpClient
            .Builder()
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    private val plain = PlainHttpPluginClient()

    override fun request(
        method: PluginHttpMethod,
        uri: URI,
        body: ByteArray?,
        headers: Map<String, String>,
        policy: PluginHttpPolicy,
        control: PluginCallControl,
    ): PluginHttpResponse {
        val deadline = minOf(control.deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(10))
        var target = policy.check(uri)
        repeat(5) { redirects ->
            require(!control.shouldStop()) { "Plugin HTTP timed out" }
            // The limiter may sleep; recompute the transport deadline afterwards.
            policy.admit(target, control)
            val remaining = deadline - System.nanoTime()
            require(remaining > 0 && !control.shouldStop()) { "Plugin HTTP timed out" }
            val response =
                if (target.scheme == "http") {
                    val plainResponse = plain.send(method, target, body, headers, deadline, MaxLyricBytes, control)
                    PluginHttpResponse(plainResponse.status, plainResponse.body).let {
                        Triple(it.status, it.body, plainResponse.location)
                    }
                } else {
                    val request =
                        Request
                            .Builder()
                            .url(target.toASCIIString())
                            .method(
                                method.name,
                                if (method == PluginHttpMethod.GET) {
                                    null
                                } else {
                                    object : RequestBody() {
                                        override fun contentType() = null

                                        override fun contentLength() = body?.size?.toLong() ?: 0L

                                        override fun isOneShot() = true

                                        override fun writeTo(sink: BufferedSink) {
                                            if (body != null) sink.write(body)
                                        }
                                    }
                                },
                            ).headers(
                                Headers
                                    .Builder()
                                    .apply {
                                        headers.forEach { (name, value) -> addUnsafeNonAscii(name, value) }
                                    }.build(),
                            ).build()
                    val call = client.newCall(request)
                    call.timeout().timeout(remaining, TimeUnit.NANOSECONDS)
                    try {
                        control.attach(call)
                        call.execute().use { response ->
                            val bytes = response.body.byteStream().readBounded(MaxLyricBytes)
                            require(!control.shouldStop() && System.nanoTime() < deadline) { "Plugin HTTP timed out" }
                            Triple(response.code, bytes, response.header("Location"))
                        }
                    } finally {
                        control.detach(call)
                    }
                }
            val status = response.first
            val bodyBytes = response.second
            val location = response.third
            if (method != PluginHttpMethod.GET || status !in listOf(301, 302, 303, 307, 308) || location == null) {
                return PluginHttpResponse(status, bodyBytes)
            }
            require(redirects < 4) { "Too many plugin HTTP redirects" }
            target = policy.check(target.resolve(location))
        }
        throw LyricsPluginException("Too many plugin HTTP redirects")
    }
}
