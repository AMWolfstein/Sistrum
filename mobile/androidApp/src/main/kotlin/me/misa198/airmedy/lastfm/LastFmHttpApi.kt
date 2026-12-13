package me.misa198.airmedy.lastfm

import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

internal data class LastFmCredentials(val apiKey: String, val apiSecret: String) {
    val isConfigured: Boolean get() = apiKey.isNotBlank() && apiSecret.isNotBlank()
}

internal object LastFmWire {
    const val ApiBase = "https://ws.audioscrobbler.com/2.0/"
    const val AuthBase = "https://www.last.fm/api/auth/"
    const val Callback = "airmedy://auth"

    fun signature(params: Map<String, String>, secret: String): String {
        val input = params
            .filterKeys { it != "format" && it != "callback" && it != "api_sig" }
            .toSortedMap()
            .entries
            .joinToString("") { (key, value) -> key + value } + secret
        return MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun encode(pairs: List<Pair<String, String>>): String =
        pairs.joinToString("&") { (key, value) -> escape(key) + "=" + escape(value) }

    fun escape(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
        .replace("+", "%20")

    fun prepare(params: Map<String, String>, credentials: LastFmCredentials, signed: Boolean): List<Pair<String, String>> {
        val all = params.toMutableMap()
        all["api_key"] = credentials.apiKey
        all["format"] = "json"
        if (signed) all["api_sig"] = signature(all, credentials.apiSecret)
        return all.entries
            .sortedBy { it.key }
            .map { it.key to it.value }
    }

    fun trackParams(
        method: String,
        track: LastFmTrack,
        session: LastFmSession,
        includeDetails: Boolean,
    ): Map<String, String> {
        val params = mutableMapOf(
            "method" to method,
            "sk" to session.key,
            "artist" to track.artist,
            "track" to track.title,
        )
        if (includeDetails) {
            track.album.takeIf { it.isNotBlank() && it != "Unknown Album" }?.let { params["album"] = it }
            track.albumArtist.takeIf(String::isNotBlank)?.let { params["albumArtist"] = it }
            track.trackNumber.takeIf { it > 0 }?.let { params["trackNumber"] = it.toString() }
            track.duration.takeIf { it > 0 }?.let { params["duration"] = it.toString() }
        }
        return params
    }

    fun authorizationUrl(credentials: LastFmCredentials, callback: String): String? {
        if (!credentials.isConfigured) return null
        return AuthBase + "?" + encode(listOf("api_key" to credentials.apiKey, "cb" to callback))
    }
}

/** Desktop-compatible signature helper used by the existing unit tests. */
internal fun lastFmSignature(params: Map<String, String>, secret: String): String =
    LastFmWire.signature(params, secret)

/** Accepts the desktop `airmedy://auth` callback and the legacy `airmedy://lastfm/auth`. */
internal fun isLastFmAuthRoute(scheme: String?, host: String?, path: String?): Boolean =
    scheme.equals("airmedy", ignoreCase = true) && when {
        host.equals("auth", ignoreCase = true) && path.isNullOrEmpty() -> true
        host.equals("lastfm", ignoreCase = true) && path == "/auth" -> true
        else -> false
    }

internal fun isLastFmAuthCallback(scheme: String?, host: String?, path: String?, token: String?): Boolean {
    if (!isLastFmAuthRoute(scheme, host, path) || token.isNullOrBlank()) return false
    if (token.length !in 1..256) return false
    val allowed = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~"
    return token.all { it in allowed }
}

internal fun lastFmAvatarUrl(response: JsonObject): String? =
    (response["user"]?.jsonObject?.get("image") as? JsonArray)
        ?.mapNotNull { (it as? JsonObject)?.get("#text")?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank) }
        ?.lastOrNull()

internal class LastFmHttpApi(
    private val credentials: LastFmCredentials,
    private val apiBase: String = LastFmWire.ApiBase,
    private val authBase: String = LastFmWire.AuthBase,
    private val client: OkHttpClient = defaultClient(),
) : LastFmApi {
    private val json = Json { ignoreUnknownKeys = true }

    override val isConfigured: Boolean get() = credentials.isConfigured

    override fun authorizationUrl(callback: String): String? =
        if (!isConfigured) null else authBase + "?" +
            LastFmWire.encode(listOf("api_key" to credentials.apiKey, "cb" to callback))

    override suspend fun session(token: String): LastFmSession {
        if (!isConfigured) throw LastFmError.NotConfigured
        val data = send(
            Request.Builder()
                .url(apiBase + "?" + LastFmWire.encode(LastFmWire.prepare(mapOf("method" to "auth.getSession", "token" to token), credentials, true)))
                .get()
                .build(),
        )
        val root = runCatching { json.parseToJsonElement(data.decodeToString()).jsonObject }.getOrNull()
            ?: throw LastFmError.InvalidResponse
        val session = runCatching { root["session"]?.jsonObject }.getOrNull()
        // Desktop decodes both as strings; a number is a malformed response.
        fun text(name: String) = (session?.get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val username = text("name")
        val key = text("key")
        if (username.isBlank() || key.isBlank()) throw LastFmError.InvalidResponse
        return LastFmSession(username, key)
    }

    override suspend fun avatarUrl(username: String): String? {
        if (!isConfigured) throw LastFmError.NotConfigured
        val data = send(
            Request.Builder()
                .url(apiBase + "?" + LastFmWire.encode(LastFmWire.prepare(mapOf("method" to "user.getInfo", "user" to username), credentials, false)))
                .get()
                .build(),
        )
        val root = runCatching { json.parseToJsonElement(data.decodeToString()).jsonObject }.getOrNull()
            ?: throw LastFmError.InvalidResponse
        val url = lastFmAvatarUrl(root) ?: return null
        return url.takeIf { it.startsWith("https://") }
    }

    override suspend fun updateNowPlaying(track: LastFmTrack, session: LastFmSession) {
        submit(LastFmWire.trackParams("track.updateNowPlaying", track, session, includeDetails = true))
    }

    override suspend fun scrobble(track: LastFmTrack, startedAtSeconds: Long, session: LastFmSession) {
        val params = LastFmWire.trackParams("track.scrobble", track, session, includeDetails = true).toMutableMap()
        params["timestamp"] = startedAtSeconds.toString()
        val data = submit(params)
        ignoredScrobbleCode(data)?.let { throw LastFmError.ScrobbleIgnored(it) }
    }

    override suspend fun setLoved(loved: Boolean, track: LastFmTrack, session: LastFmSession) {
        submit(LastFmWire.trackParams(if (loved) "track.love" else "track.unlove", track, session, includeDetails = false))
    }

    private suspend fun submit(params: Map<String, String>): ByteArray {
        if (!isConfigured) throw LastFmError.NotConfigured
        val body = LastFmWire.encode(LastFmWire.prepare(params, credentials, true))
        return send(
            Request.Builder()
                .url(apiBase)
                .post(body.toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType()))
                .build(),
        )
    }

    private suspend fun send(request: Request): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, error: java.io.IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }

            override fun onResponse(call: okhttp3.Call, response: Response) {
                try {
                    response.use {
                        val data = it.body?.bytes() ?: ByteArray(0)
                        val parsed = runCatching { json.parseToJsonElement(data.decodeToString()).jsonObject }.getOrNull()
                        val error = parsed?.get("error")?.jsonPrimitive?.intOrNull
                        if (error != null && error != 0) {
                            val message = parsed["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            if (continuation.isActive) continuation.resumeWithException(LastFmError.Api(error, message))
                            return
                        }
                        if (!it.isSuccessful) {
                            if (continuation.isActive) continuation.resumeWithException(LastFmError.InvalidResponse)
                            return
                        }
                        if (continuation.isActive) continuation.resume(data)
                    }
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    companion object {
        fun ignoredScrobbleCode(data: ByteArray): Int? {
            val root = runCatching { Json.parseToJsonElement(data.decodeToString()).jsonObject }.getOrNull() ?: return null
            val scrobbles = root["scrobbles"]?.jsonObject ?: return null
            fun int(value: kotlinx.serialization.json.JsonElement?): Int? =
                value?.jsonPrimitive?.intOrNull ?: value?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            val attr = scrobbles["@attr"]?.jsonObject
            if ((int(attr?.get("ignored")) ?: 0) <= 0) return null
            val entries = when (val value = scrobbles["scrobble"]) {
                is JsonArray -> value.mapNotNull { it as? JsonObject }
                is JsonObject -> listOf(value)
                else -> emptyList()
            }
            return entries.mapNotNull { int(it["ignoredMessage"]?.jsonObject?.get("code")) }
                .firstOrNull { it != 0 } ?: -1
        }

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
