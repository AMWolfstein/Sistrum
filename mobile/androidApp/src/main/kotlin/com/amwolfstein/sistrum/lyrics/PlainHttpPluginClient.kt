package com.amwolfstein.sistrum.lyrics

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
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
    internal data class Response(
        val status: Int,
        val location: String?,
        val body: ByteArray,
    )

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
                val parser = ResponseParser(limit)
                val buffer = ByteArray(8192)
                while (true) {
                    if (control.shouldStop()) throw LyricsPluginException("HTTP request timed out")
                    if (deadlineNanos - System.nanoTime() <= 0) throw LyricsPluginException("HTTP request timed out")
                    val count =
                        try {
                            input.read(buffer)
                        } catch (timeout: SocketTimeoutException) {
                            if (System.nanoTime() >= deadlineNanos || control.shouldStop()) {
                                throw LyricsPluginException("HTTP request timed out")
                            }
                            continue
                        } catch (failure: java.io.IOException) {
                            if (control.shouldStop()) throw LyricsPluginException("HTTP request timed out", failure)
                            throw failure
                        }
                    if (count < 0) {
                        val finished = parser.result(atEnd = true)
                        if (finished != null) return finished
                    } else {
                        parser.append(buffer, 0, count)
                        val finished = parser.result(atEnd = false)
                        if (finished != null) return finished
                    }
                }
            } finally {
                control.detachSocket(socket)
            }
        }
    }

    /** The system resolver cannot be interrupted, so it is waited for, never called, on this thread. */
    private fun resolve(
        host: String,
        deadlineNanos: Long,
        control: PluginCallControl,
    ): InetAddress = await(submitBlocking { resolveHost(host) }, deadlineNanos, control) {}

    private fun writeWithDeadline(
        socket: Socket,
        request: ByteArray,
        deadlineNanos: Long,
        control: PluginCallControl,
    ) {
        val task =
            submitBlocking {
                socket.getOutputStream().apply {
                    write(request)
                    flush()
                }
            }
        await(task, deadlineNanos, control) { runCatching { socket.close() } }
    }

    private fun <T> submitBlocking(task: Callable<T>): Future<T> {
        val future = FutureTask(task)
        return try {
            BlockingExecutor.execute(future)
            future
        } catch (rejected: RejectedExecutionException) {
            throw LyricsPluginException("HTTP request timed out", rejected)
        }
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

    /**
     * Incremental response parser: headers are scanned once, framed bodies accumulate directly in
     * a bounded buffer, and only the final body is copied out.
     */
    private class ResponseParser(
        private val limit: Int,
    ) {
        private enum class State { Headers, ContentLength, ChunkSize, ChunkData, ChunkCrlf, ChunkEnd, CloseBody, Done }

        private var buffer = ByteArray(8192)
        private var start = 0
        private var end = 0
        private var state = State.Headers
        private var status = 0
        private var location: String? = null
        private var contentLength = 0
        private var chunkRemaining = 0
        private val body = ByteArrayOutputStream()
        private var result: Response? = null

        fun append(
            data: ByteArray,
            offset: Int,
            length: Int,
        ) {
            if (length <= 0) return
            if (end + length > buffer.size) {
                compact()
                if (end + length > buffer.size) {
                    buffer = buffer.copyOf(maxOf(buffer.size * 2, end + length))
                }
            }
            System.arraycopy(data, offset, buffer, end, length)
            end += length
        }

        fun result(atEnd: Boolean): Response? {
            result?.let { return it }
            parseAvailable(atEnd)
            result?.let { return it }
            if (atEnd) {
                if (state == State.CloseBody) {
                    result = Response(status, location, body.toByteArray())
                    return result
                }
                throw LyricsPluginException("HTTP response truncated")
            }
            return null
        }

        private fun parseAvailable(atEnd: Boolean) {
            while (result == null) {
                when (state) {
                    State.Done -> {
                        return
                    }

                    State.Headers -> {
                        if (!parseHeaders()) return
                    }

                    State.ContentLength -> {
                        val available = end - start
                        if (available <= 0) return
                        val take = minOf(available, contentLength - body.size())
                        body.write(buffer, start, take)
                        start += take
                        if (body.size() == contentLength) {
                            result = Response(status, location, body.toByteArray())
                            state = State.Done
                        }
                        compact()
                        if (result == null) return
                    }

                    State.ChunkSize -> {
                        if (!parseChunkSize()) return
                    }

                    State.ChunkData -> {
                        val available = end - start
                        if (available <= 0) return
                        val take = minOf(available, chunkRemaining)
                        body.write(buffer, start, take)
                        start += take
                        chunkRemaining -= take
                        if (chunkRemaining == 0) state = State.ChunkCrlf
                        compact()
                        if (chunkRemaining > 0) return
                    }

                    State.ChunkCrlf -> {
                        if (end - start < 2) return
                        require(buffer[start] == 13.toByte() && buffer[start + 1] == 10.toByte()) {
                            "invalid HTTP chunk"
                        }
                        start += 2
                        state = State.ChunkSize
                        compact()
                    }

                    State.ChunkEnd -> {
                        if (!parseChunkEnd()) return
                    }

                    State.CloseBody -> {
                        val available = end - start
                        if (available > 0) {
                            require(body.size() + available <= limit) { "HTTP response too large" }
                            body.write(buffer, start, available)
                            start = end
                            compact()
                        }
                        return
                    }
                }
            }
        }

        private fun parseHeaders(): Boolean {
            val headerEnd =
                find(buffer, CRLFCRLF, start, end) ?: run {
                    if (end - start > MaxHeaderBytes) throw LyricsPluginException("HTTP headers too large")
                    return false
                }
            if (headerEnd - start > MaxHeaderBytes) throw LyricsPluginException("HTTP headers too large")
            val lines = buffer.copyOfRange(start, headerEnd).decodeToString().split("\r\n")
            val parts = lines.firstOrNull()?.split(' ', limit = 3).orEmpty()
            val code = parts.getOrNull(1)?.toIntOrNull()
            require(
                parts.size >= 2 && parts[0].startsWith("HTTP/1.") && parts[1].length == 3 &&
                    code != null && code in 100..599 && code != 101,
            ) { "invalid HTTP response" }
            status = code
            val fields = mutableMapOf<String, String>()
            for (line in lines.drop(1)) {
                val colon = line.indexOf(':')
                require(colon > 0) { "invalid HTTP header" }
                val name = line.substring(0, colon).lowercase()
                val value = line.substring(colon + 1).trim()
                fields[name] = fields[name]?.let { "$it, $value" } ?: value
            }
            start = headerEnd + 4
            if (status < 200) {
                compact()
                return true
            }
            location = fields["location"]
            when {
                status == 204 || status == 304 -> {
                    result = Response(status, location, ByteArray(0))
                    state = State.Done
                }

                fields["transfer-encoding"] != null -> {
                    require(fields.getValue("transfer-encoding").lowercase() == "chunked") {
                        "unsupported HTTP transfer encoding"
                    }
                    state = State.ChunkSize
                }

                fields["content-length"] != null -> {
                    val length = fields.getValue("content-length").toIntOrNull()
                    require(length != null && length >= 0) { "invalid HTTP content length" }
                    require(length <= limit) { "HTTP response too large" }
                    contentLength = length
                    if (length == 0) {
                        result = Response(status, location, ByteArray(0))
                        state = State.Done
                    } else {
                        state = State.ContentLength
                    }
                }

                else -> {
                    state = State.CloseBody
                }
            }
            compact()
            return true
        }

        private fun parseChunkSize(): Boolean {
            val lineEnd =
                find(buffer, CRLF, start, end) ?: run {
                    if (end - start > 64) throw LyricsPluginException("invalid HTTP chunk")
                    return false
                }
            val sizeText =
                buffer
                    .copyOfRange(start, lineEnd)
                    .decodeToString()
                    .substringBefore(';')
                    .trim()
            require(sizeText.isNotEmpty() && sizeText.length <= 8) { "invalid HTTP chunk" }
            val size = sizeText.toIntOrNull(16)
            require(size != null && size >= 0) { "invalid HTTP chunk" }
            start = lineEnd + 2
            if (size == 0) {
                state = State.ChunkEnd
            } else {
                require(body.size() + size <= limit) { "HTTP response too large" }
                chunkRemaining = size
                state = State.ChunkData
            }
            compact()
            return true
        }

        private fun parseChunkEnd(): Boolean {
            if (end - start >= 2 && buffer[start] == 13.toByte() && buffer[start + 1] == 10.toByte()) {
                result = Response(status, location, body.toByteArray())
                state = State.Done
                return true
            }
            if (find(buffer, CRLFCRLF, start, end) != null) {
                result = Response(status, location, body.toByteArray())
                state = State.Done
                return true
            }
            return false
        }

        private fun compact() {
            if (start == 0) return
            val remaining = end - start
            if (remaining > 0) System.arraycopy(buffer, start, buffer, 0, remaining)
            end = remaining
            start = 0
        }
    }

    companion object {
        const val MaxHeaderBytes = 64 shl 10
        private const val MaxBlockingThreads = 4
        private val CRLF = byteArrayOf(13, 10)
        private val CRLFCRLF = byteArrayOf(13, 10, 13, 10)
        private val BlockingExecutor =
            ThreadPoolExecutor(
                MaxBlockingThreads,
                MaxBlockingThreads,
                30L,
                TimeUnit.SECONDS,
                SynchronousQueue(),
            ) { work ->
                Thread(work, "sistrum-plain-http").apply { isDaemon = true }
            }.apply { allowCoreThreadTimeOut(true) }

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
            val text =
                buildString {
                    append(method.name).append(' ').append(target).append(" HTTP/1.1\r\n")
                    fields.forEach { (name, value) -> append(name).append(": ").append(value).append("\r\n") }
                    append("\r\n")
                }.encodeToByteArray()
            return if (body == null) text else text + body
        }

        /** Parses one complete response, or null while more bytes are needed. */
        fun parse(
            raw: ByteArray,
            atEnd: Boolean,
            limit: Int,
        ): Response? {
            val parser = ResponseParser(limit)
            parser.append(raw, 0, raw.size)
            return parser.result(atEnd)
        }

        private fun find(
            haystack: ByteArray,
            needle: ByteArray,
            from: Int,
            to: Int,
        ): Int? {
            if (to - from < needle.size) return null
            for (index in from..to - needle.size) {
                if (haystack[index] != needle[0]) continue
                if (needle.indices.all { haystack[index + it] == needle[it] }) return index
            }
            return null
        }
    }
}
