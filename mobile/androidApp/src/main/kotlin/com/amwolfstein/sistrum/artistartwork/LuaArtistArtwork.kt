package com.amwolfstein.sistrum.artistartwork

import com.amwolfstein.sistrum.lyrics.LuaPluginHost
import com.amwolfstein.sistrum.lyrics.PluginCallControl
import com.amwolfstein.sistrum.lyrics.PluginHttp
import com.amwolfstein.sistrum.lyrics.PluginRateLimiter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal interface ArtistArtworkRuntime {
    suspend fun validate(
        manifest: ArtistArtworkManifest,
        script: ByteArray,
    )

    suspend fun search(
        manifest: ArtistArtworkManifest,
        script: ByteArray,
        installationId: String,
        query: ArtistArtworkQuery,
    ): List<ArtistArtworkCandidate>
}

internal class ArtistArtworkLuaProvider(
    private val manifest: ArtistArtworkManifest,
    private val script: ByteArray,
    private val installationId: String,
    private val runtime: ArtistArtworkRuntime,
) : ArtistArtworkProvider {
    override val name: String get() = manifest.name
    override val requiresMusicBrainz: Boolean get() = manifest.requiresMusicBrainz
    override val imageHosts: List<String> get() = manifest.imageHosts ?: manifest.allowedHosts
    override val allowedHosts: List<String> get() = manifest.allowedHosts
    override val rateLimits: Map<String, Long> get() = manifest.rateLimits.orEmpty().mapValues { it.value.minIntervalMs.toLong() }

    override suspend fun search(query: ArtistArtworkQuery): List<ArtistArtworkCandidate> {
        val name = query.artistName.orEmpty().trim()
        require(name.encodeToByteArray().size <= 8192) { "Artist name too large" }
        require(name.isNotEmpty() || query.musicBrainzArtistID != null) {
            "Supply an artist name or MusicBrainz artist ID"
        }
        return runtime.search(manifest, script, installationId, query.copy(artistName = name.ifEmpty { null }))
    }
}

internal class LuaArtistArtworkRuntime(
    private val http: PluginHttp,
) : ArtistArtworkRuntime {
    private val workers =
        ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
            Thread(null, work, "artist-artwork-plugin", 8L shl 20).apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

    /** Store-scoped, like the desktop `ArtistArtworkRequestLimiter` shared by provider loads. */
    private val rateLimiter = PluginRateLimiter()

    override suspend fun validate(
        manifest: ArtistArtworkManifest,
        script: ByteArray,
    ) {
        execute(manifest, script, null, 1_000)
    }

    override suspend fun search(
        manifest: ArtistArtworkManifest,
        script: ByteArray,
        installationId: String,
        query: ArtistArtworkQuery,
    ): List<ArtistArtworkCandidate> {
        require(script.size <= MaxArtistScriptBytes) { "Plugin script too large" }
        val rows = execute(manifest, script, installationId to query, 12_000)
        require(rows.size <= 50) { "Too many artist candidates" }
        return withContext(Dispatchers.Default) {
            rows.map { row ->
                ensureActive()
                val imageURL = httpsUrl(row[2])
                val sourceURL = httpsUrl(row[3])
                val mbid =
                    row[4].decodeToString().ifEmpty { null }?.let {
                        require(runCatching { java.util.UUID.fromString(it) }.isSuccess) { "Invalid MusicBrainz artist ID" }
                        it
                    }
                ArtistArtworkCandidate(
                    artistName = field(row[0]),
                    externalID = field(row[1]),
                    imageURL = imageURL,
                    sourceURL = sourceURL,
                    musicBrainzArtistID = mbid,
                    disambiguation = row[5].decodeToString().ifEmpty { null },
                )
            }
        }
    }

    private suspend fun execute(
        manifest: ArtistArtworkManifest,
        script: ByteArray,
        input: Pair<String, ArtistArtworkQuery>?,
        timeoutMillis: Long,
    ): Array<Array<ByteArray>> {
        require(script.size <= MaxArtistScriptBytes) { "Plugin script too large" }
        val control = PluginCallControl(timeoutMillis)
        val validation = input == null
        return withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine { continuation ->
                val future =
                    FutureTask<Unit> {
                        try {
                            val host =
                                LuaPluginHost(
                                    allowedHosts = manifest.allowedHosts.toSet(),
                                    http = http,
                                    control = control,
                                    requireHttps = true,
                                    rateLimits = manifest.rateLimits.orEmpty().mapValues { it.value.minIntervalMs.toLong() },
                                    rateLimiter = rateLimiter,
                                    providerID = manifest.id,
                                )
                            val query = input?.second
                            val result =
                                LuaArtistNative.run(
                                    host,
                                    script,
                                    (input?.first ?: "00000000-0000-4000-8000-000000000000").encodeToByteArray(),
                                    query?.artistName.orEmpty().encodeToByteArray(),
                                    query?.musicBrainzArtistID.orEmpty().encodeToByteArray(),
                                    query?.disambiguation.orEmpty().encodeToByteArray(),
                                    query?.wikidataID.orEmpty().encodeToByteArray(),
                                    validation,
                                )
                            if (control.shouldStop()) throw ArtistArtworkPluginException("Artist artwork plugin timed out")
                            continuation.resumeWith(Result.success(result))
                        } catch (failure: Exception) {
                            continuation.resumeWithException(failure)
                        } catch (failure: LinkageError) {
                            continuation.resumeWithException(ArtistArtworkPluginException("Lua runtime unavailable", failure))
                        }
                    }
                continuation.invokeOnCancellation {
                    control.cancel()
                    future.cancel(false)
                    workers.remove(future)
                }
                if (continuation.isActive) workers.execute(future)
            }
        } ?: throw ArtistArtworkPluginException("Artist artwork plugin timed out")
    }

    private fun field(bytes: ByteArray): String {
        require(bytes.size <= 8192) { "Invalid artist image field" }
        val value = bytes.decodeToString(throwOnInvalidSequence = true)
        require(value.isNotBlank() && '\u0000' !in value) { "Invalid artist image field" }
        return value
    }

    private fun httpsUrl(bytes: ByteArray): String {
        val value = field(bytes)
        val uri =
            runCatching { java.net.URI(value) }.getOrNull()
                ?: throw ArtistArtworkPluginException("Artist image URLs must use HTTPS")
        require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null && uri.port == -1) {
            "Artist image URLs must use HTTPS"
        }
        return value
    }
}

internal object LuaArtistNative {
    init {
        val hostLibrary = System.getProperty("sistrum.lyrics.hostLibrary")
        if (hostLibrary == null) System.loadLibrary("sistrum_lyrics") else System.load(hostLibrary)
    }

    external fun run(
        host: LuaPluginHost,
        script: ByteArray,
        installationId: ByteArray,
        artistName: ByteArray,
        musicBrainzArtistID: ByteArray,
        disambiguation: ByteArray,
        wikidataID: ByteArray,
        validation: Boolean,
    ): Array<Array<ByteArray>>
}
