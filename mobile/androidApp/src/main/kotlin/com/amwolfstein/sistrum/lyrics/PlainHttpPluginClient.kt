package com.amwolfstein.sistrum.lyrics

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Port of the pinned desktop `PlainHTTPPluginClient`. HTTP/1.1 with `Connection: close` and
 * `Accept-Encoding: identity`; bodies are framed by Content-Length, chunked encoding or the peer
 * closing the connection. Headers are capped at 64 KiB before the body limit is applied.
 */
internal class PlainHttpPluginClient(
    /** Loopback tests point this at their local server, exactly like the Swift `port` field. */
    private val port: Int = 80,
    private val resolveHost: (String) -> InetAddress = InetAddress::getByName,
    private val newSocket: () -> Socket = ::Socket,
) {
    internal data class Response(val status: Int, val location: String?, val body: ByteArray)

    fun send(
        method: PluginHttpMethod,
        uri: URI,
        body: ByteArray?,
        headers: Map<String, String>,
        deadlineNanos: Long,
        limit: Int,
        control: PluginCallControl,
    ): Response {
        require(uri.scheme == "http" && !uri.host.isNullOrEmpty() && uri.userInfo == null) {
            "unsupported HTTP scheme"
        }
        val request = request(uri, headers, method, body)
        val targetPort = if (uri.port == -1) port else uri.port
        require(targetPort in 1..65535) { "invalid HTTP port" }
        val address = resolve(uri.host, deadlineNanos, control)
        newSocket().use { socket ->
            try {
                // Attached before connect: closing the socket is what aborts a blocked connect.
                control.attachSocket(socket)
                val remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
                require(remainingMillis > 0 && !control.shouldStop()) { "HTTP request timed out" }
                try {
                    socket.connect(InetSocketAddress(address, targetPort), remainingMillis.toInt().coerceAtLeast(1))
                } catch (failure: java.io.IOException) {
                    if (control.shouldStop()) throw LyricsPluginException("HTTP request timed out", failure)
                    throw failure
                }
                socket.soTimeout = remainingMillis.coerceIn(1, 100).toInt()
                writeWithDeadline(socket, request, deadlineNanos, control)
                val input = socket.getInputStream()
                val raw = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var atEnd = false
                while (true) {
                    if (control.shouldStop()) throw LyricsPluginException("HTTP request timed out")
                    val remaining = deadlineNanos - System.nanoTime()
                    if (remaining <= 0) throw LyricsPluginException("HTTP request timed out")
                    val parsed = parse(raw.toByteArray(), atEnd = false, limit = limit)
                    if (parsed != null) return parsed
                    val count = try {
                        input.read(buffer)
                    } catch (timeout: SocketTimeoutException) {
                        if (System.nanoTime() >= deadlineNanos || control.shouldStop()) {
                            throw LyricsPluginException("HTTP request timed out")
                        }
                        continue
                    } catch (failure: java.io.IOException) {
                        if (control.shouldStop()) throw LyricsPluginException("HTTP request timed out")
                        throw failure
                    }
                    if (count < 0) {
                        atEnd = true
                    } else {
                        raw.write(buffer, 0, count)
                        require(raw.size() <= limit + MaxHeaderBytes * 2) { "HTTP response too large" }
                    }
                    // Only EOF means the peer closed; a short read is not the end of a framed body.
                    val finished = parse(raw.toByteArray(), atEnd = atEnd, limit = limit)
                    if (finished != null) return finished
                    if (atEnd) throw LyricsPluginException("HTTP response truncated")
                }
            } finally {
                control.detachSocket(socket)
            }
        }
    }

    /** The system resolver cannot be interrupted, so it is waited for, never called, on this thread. */
    private fun resolve(host: String, deadlineNanos: Long, control: PluginCallControl): InetAddress =
        await(BlockingExecutor.submit<InetAddress> { resolveHost(host) }, deadlineNanos, control) {}

    private fun writeWithDeadline(
        socket: Socket,
        request: ByteArray,
        deadlineNanos: Long,
        control: PluginCallControl,
    ) {
        val task = BlockingExecutor.submit {
            socket.getOutputStream().apply {
                write(request)
                flush()
            }
        }
        await(task, deadlineNanos, control) { runCatching { socket.close() } }
    }

    private fun <T> await(
        task: java.util.concurrent.Future<T>,
        deadlineNanos: Long,
        control: PluginCallControl,
        abort: () -> Unit,
    ): T {
        while (true) {
            if (control.shouldStop() || System.nanoTime() >= deadlineNanos) {
                task.cancel(true)
                abort()
                throw LyricsPluginException("HTTP request timed out")
            }
            try {
                return task.get(20, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                // Keep polling so cancellation reaches a resolve or a write that stopped progressing.
            } catch (failure: java.util.concurrent.ExecutionException) {
                abort()
                throw (failure.cause as? Exception ?: LyricsPluginException("HTTP send failed", failure))
            } catch (interrupted: InterruptedException) {
                task.cancel(true)
                Thread.currentThread().interrupt()
                throw LyricsPluginException("HTTP request interrupted", interrupted)
            }
        }
    }

    companion object {
        const val MaxHeaderBytes = 64 shl 10
        private val BlockingExecutor = java.util.concurrent.Executors.newCachedThreadPool { work ->
            Thread(work, "sistrum-plain-http").apply { isDaemon = true }
        }

        fun request(
            uri: URI,
            headers: Map<String, String>,
            method: PluginHttpMethod = PluginHttpMethod.GET,
            body: ByteArray? = null,
        ): ByteArray {
            var target = uri.rawPath?.takeIf(String::isNotEmpty) ?: "/"
            uri.rawQuery?.let { target += "?$it" }
            val fields = linkedMapOf("Host" to (uri.host ?: ""), "User-Agent" to "Sistrum/1.0")
            headers.toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (name, value) ->
                val existing = fields.keys.firstOrNull { it.equals(name, ignoreCase = true) }
                if (existing != null) fields[existing] = value else fields[name] = value
            }
            fields["Accept-Encoding"] = "identity"
            fields["Connection"] = "close"
            if (method != PluginHttpMethod.GET) fields["Content-Length"] = (body?.size ?: 0).toString()
            val unsafe = { value: String -> value.any { it == '\r' || it == '\n' || it == '\u0000' } }
            require(!unsafe(target) && ' ' !in target) { "invalid plugin HTTP request" }
            require(fields.all { (name, value) -> !unsafe(name) && ':' !in name && !unsafe(value) }) {
                "invalid plugin HTTP request"
            }
            val text = buildString {
                append(method.name).append(' ').append(target).append(" HTTP/1.1\r\n")
                fields.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
                append("\r\n")
            }.encodeToByteArray()
            return if (body == null) text else text + body
        }

        /** Parses one complete response, or null while more bytes are needed. */
        fun parse(raw: ByteArray, atEnd: Boolean, limit: Int): Response? {
            var bodyStart = 0
            var status: Int
            var lines: List<String>
            do {
                val headerEnd = find(raw, byteArrayOf(13, 10, 13, 10), bodyStart)
                if (headerEnd == null) {
                    if (raw.size > MaxHeaderBytes) throw LyricsPluginException("HTTP headers too large")
                    if (atEnd) throw LyricsPluginException("HTTP response truncated")
                    return null
                }
                if (headerEnd > MaxHeaderBytes) throw LyricsPluginException("HTTP headers too large")
                lines = raw.copyOfRange(bodyStart, headerEnd).decodeToString().split("\r\n")
                val parts = lines.firstOrNull()?.split(' ', limit = 3).orEmpty()
                val code = parts.getOrNull(1)?.toIntOrNull()
                require(parts.size >= 2 && parts[0].startsWith("HTTP/1.") && parts[1].length == 3 &&
                    code != null && code in 100..599 && code != 101
                ) { "invalid HTTP response" }
                status = code
                bodyStart = headerEnd + 4
            } while (status < 200)

            val fields = mutableMapOf<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                require(colon > 0) { "invalid HTTP header" }
                val name = line.substring(0, colon).lowercase()
                val value = line.substring(colon + 1).trim()
                fields[name] = fields[name]?.let { "$it, $value" } ?: value
            }
            fun response(body: ByteArray) = Response(status, fields["location"], body)
            if (status == 204 || status == 304) return response(ByteArray(0))
            fields["transfer-encoding"]?.let { encoding ->
                require(encoding.lowercase() == "chunked") { "unsupported HTTP transfer encoding" }
                val body = ByteArrayOutputStream()
                var offset = bodyStart
                while (true) {
                    val lineEnd = find(raw, byteArrayOf(13, 10), offset)
                        ?: return if (atEnd) throw LyricsPluginException("HTTP response truncated") else null
                    val sizeText = raw.copyOfRange(offset, lineEnd).decodeToString()
                        .substringBefore(';').trim()
                    require(sizeText.isNotEmpty() && sizeText.length <= 8) { "invalid HTTP chunk" }
                    val size = sizeText.toIntOrNull(16)
                    require(size != null && size >= 0) { "invalid HTTP chunk" }
                    offset = lineEnd + 2
                    if (size == 0) {
                        if (raw.size >= offset + 2 && raw[offset] == 13.toByte() && raw[offset + 1] == 10.toByte()) {
                            return response(body.toByteArray())
                        }
                        if (find(raw, byteArrayOf(13, 10, 13, 10), offset) != null) return response(body.toByteArray())
                        return if (atEnd) throw LyricsPluginException("HTTP response truncated") else null
                    }
                    require(body.size() + size <= limit) { "HTTP response too large" }
                    if (raw.size < offset + size + 2) {
                        return if (atEnd) throw LyricsPluginException("HTTP response truncated") else null
                    }
                    require(raw[offset + size] == 13.toByte() && raw[offset + size + 1] == 10.toByte()) {
                        "invalid HTTP chunk"
                    }
                    body.write(raw, offset, size)
                    offset += size + 2
                }
            }
            fields["content-length"]?.let { lengthText ->
                val length = lengthText.toIntOrNull()
                require(length != null && length >= 0) { "invalid HTTP content length" }
                require(length <= limit) { "HTTP response too large" }
                if (raw.size - bodyStart < length) {
                    return if (atEnd) throw LyricsPluginException("HTTP response truncated") else null
                }
                return response(raw.copyOfRange(bodyStart, bodyStart + length))
            }
            require(raw.size - bodyStart <= limit) { "HTTP response too large" }
            return if (atEnd) response(raw.copyOfRange(bodyStart, raw.size)) else null
        }

        private fun find(haystack: ByteArray, needle: ByteArray, from: Int): Int? {
            if (haystack.size < needle.size || from > haystack.size - needle.size) return null
            for (index in from..haystack.size - needle.size) {
                if (haystack[index] != needle[0]) continue
                if (needle.indices.all { haystack[index + it] == needle[it] }) return index
            }
            return null
        }
    }
}
