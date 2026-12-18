package com.amwolfstein.sistrum.musicbrainz

import com.amwolfstein.sistrum.library.storage.SistrumDatabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal interface MusicBrainzCache {
    suspend fun payload(
        key: String,
        nowMillis: Long,
    ): ByteArray?

    suspend fun save(
        key: String,
        payload: ByteArray,
        nowMillis: Long,
        expiresAtMillis: Long?,
    )

    suspend fun deleteExpired(nowMillis: Long)

    suspend fun delete(key: String)
}

internal class LocalMusicBrainzCache(
    private val database: SistrumDatabase,
) : MusicBrainzCache {
    private fun db() = database.openHelper.writableDatabase

    override suspend fun payload(
        key: String,
        nowMillis: Long,
    ): ByteArray? =
        db()
            .query(
                "SELECT payload FROM musicbrainz_cache WHERE request_key = ? AND (expires_at IS NULL OR expires_at > ?)",
                arrayOf<Any?>(key, nowMillis),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }

    override suspend fun save(
        key: String,
        payload: ByteArray,
        nowMillis: Long,
        expiresAtMillis: Long?,
    ) {
        db().execSQL(
            "INSERT OR REPLACE INTO musicbrainz_cache (request_key, payload, fetched_at, expires_at) VALUES (?,?,?,?)",
            arrayOf<Any?>(key, payload, nowMillis, expiresAtMillis),
        )
    }

    override suspend fun deleteExpired(nowMillis: Long) {
        db().execSQL("DELETE FROM musicbrainz_cache WHERE expires_at IS NOT NULL AND expires_at <= ?", arrayOf<Any?>(nowMillis))
    }

    override suspend fun delete(key: String) {
        db().execSQL("DELETE FROM musicbrainz_cache WHERE request_key = ?", arrayOf<Any?>(key))
    }
}

internal data class MusicBrainzHttpResponse(
    val status: Int,
    val body: ByteArray,
    val retryAfter: String? = null,
) {
    val shouldRetry: Boolean get() = status == 429 || status == 503
}

internal interface MusicBrainzTransport {
    suspend fun send(url: String): MusicBrainzHttpResponse

    fun close() {}
}

internal class MusicBrainzHttpClient(
    private val client: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build(),
    private val userAgent: String = "Sistrum/1.0.0 (https://github.com/AMWolfstein/Sistrum)",
) : MusicBrainzTransport {
    @Volatile private var active: okhttp3.Call? = null

    override suspend fun send(url: String): MusicBrainzHttpResponse =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("User-Agent", userAgent)
                    .header("Accept", "application/json")
                    .get()
                    .build()
            val call = client.newCall(request)
            active = call
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : okhttp3.Callback {
                    override fun onFailure(
                        call: okhttp3.Call,
                        error: java.io.IOException,
                    ) {
                        active = null
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }

                    override fun onResponse(
                        call: okhttp3.Call,
                        response: okhttp3.Response,
                    ) {
                        active = null
                        try {
                            response.use {
                                val body = it.body?.bytes() ?: ByteArray(0)
                                if (continuation.isActive) {
                                    continuation.resume(
                                        MusicBrainzHttpResponse(
                                            status = it.code,
                                            body = body,
                                            retryAfter = it.header("Retry-After"),
                                        ),
                                    )
                                }
                            }
                        } catch (error: Throwable) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                },
            )
        }

    override fun close() {
        active?.cancel()
        active = null
    }
}

internal class MusicBrainzRequestPool(
    private val transport: MusicBrainzTransport,
    private val clock: MusicBrainzClock = MusicBrainzClock.continuous,
) {
    private val mutex = Mutex()
    private var nextStartMillis = 0L

    @Volatile private var closed = false

    suspend fun send(url: String): MusicBrainzHttpResponse {
        if (closed) throw kotlinx.coroutines.CancellationException()
        return mutex.withLock {
            if (closed) throw kotlinx.coroutines.CancellationException()
            var response = attempt(url)
            if (response.shouldRetry) response = attempt(url)
            response
        }
    }

    fun shutdown() {
        closed = true
        transport.close()
    }

    private suspend fun attempt(url: String): MusicBrainzHttpResponse {
        val wait = nextStartMillis - clock.nowMillis()
        if (wait > 0) clock.sleep(wait)
        if (closed) throw kotlinx.coroutines.CancellationException()
        nextStartMillis = clock.nowMillis() + RateLimitMillis
        val response = transport.send(url)
        if (response.shouldRetry) {
            retryDelay(response.retryAfter)?.let { nextStartMillis = maxOf(nextStartMillis, clock.nowMillis() + it) }
        }
        return response
    }

    private fun retryDelay(value: String?): Long? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { return it.coerceAtLeast(0) * 1_000 }
        val formats =
            listOf(
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy",
            )
        for (pattern in formats) {
            val formatter =
                java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("GMT")
                }
            val parsed = runCatching { formatter.parse(text) }.getOrNull() ?: continue
            return (parsed.time - clock.wallNowMillis()).coerceAtLeast(0)
        }
        return null
    }

    private companion object {
        const val RateLimitMillis = 1_100L
    }
}

internal class MusicBrainzClock(
    val nowMillis: () -> Long,
    val sleep: suspend (Long) -> Unit,
    val wallNowMillis: () -> Long = System::currentTimeMillis,
) {
    companion object {
        val continuous: MusicBrainzClock
            get() {
                val origin = System.nanoTime()
                return MusicBrainzClock(
                    nowMillis = { (System.nanoTime() - origin) / 1_000_000 },
                    sleep = { delay(it) },
                )
            }
    }
}
