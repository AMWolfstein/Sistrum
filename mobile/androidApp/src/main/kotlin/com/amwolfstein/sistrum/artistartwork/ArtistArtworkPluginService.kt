package com.amwolfstein.sistrum.artistartwork

import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.lyrics.readBounded
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzArtistQuery
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

internal interface ArtistArtworkPluginSettings {
    suspend fun automaticFetchEnabled(): Boolean

    suspend fun setAutomaticFetchEnabled(enabled: Boolean)

    suspend fun providerPreferences(): List<ArtistArtworkProviderPreference>

    suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>)
}

internal class DatabaseArtistArtworkSettings(
    private val repository: LocalLibraryRepository,
) : ArtistArtworkPluginSettings {
    override suspend fun automaticFetchEnabled() = repository.artistArtworkAutomaticFetchEnabled()

    override suspend fun setAutomaticFetchEnabled(enabled: Boolean) = repository.saveArtistArtworkAutomaticFetchEnabled(enabled)

    override suspend fun providerPreferences() = repository.artistArtworkProviderPreferences()

    override suspend fun saveProviderPreferences(providers: List<ArtistArtworkProviderPreference>) =
        repository.saveArtistArtworkProviderPreferences(providers)
}

internal fun interface ArtistArtworkImageDownload {
    suspend fun download(
        url: String,
        imageHosts: List<String>,
    ): ByteArray
}

internal class ArtistArtworkPluginService(
    private val store: ArtistArtworkPluginStore,
    private val settings: ArtistArtworkPluginSettings,
    private val musicBrainz: MusicBrainzService,
    private val download: ArtistArtworkImageDownload,
    private val report: (String) -> Unit = {},
) {
    /** Serializes list and every management write, like the desktop `PluginManagementQueue`. */
    private val operations = Mutex()

    suspend fun automaticFetchEnabled(): Boolean = settings.automaticFetchEnabled()

    suspend fun setAutomaticFetchEnabled(enabled: Boolean) = settings.setAutomaticFetchEnabled(enabled)

    suspend fun list(): List<ArtistArtworkPlugin> =
        operations.withLock {
            val preferences = effectiveOrder(settings.providerPreferences())
            preferences.map { preference ->
                val plugin = store.inspect(preference.id)
                plugin.copy(enabled = preference.enabled)
            }
        }

    suspend fun install(archive: ByteArray) =
        operations.withLock {
            currentCoroutineContext().ensureActive()
            var order = effectiveOrder(settings.providerPreferences())
            // Publishing the folder and the preference is one outcome: a cancellation after the
            // archive is published must still add it, or roll the folder back after a failed save.
            withContext(NonCancellable) {
                val id = store.install(archive)
                if (order.any { it.id == id }) return@withContext
                order = order + ArtistArtworkProviderPreference(id)
                try {
                    settings.saveProviderPreferences(order)
                } catch (error: Exception) {
                    try {
                        store.remove(id)
                    } catch (cleanup: Exception) {
                        error.addSuppressed(cleanup)
                    }
                    throw error
                }
            }
        }

    suspend fun remove(id: String) =
        operations.withLock {
            require(id != WikimediaPluginId) { "Cannot remove a bundled plugin" }
            currentCoroutineContext().ensureActive()
            var order = effectiveOrder(settings.providerPreferences())
            val index = order.indexOfFirst { it.id == id }
            if (index < 0) return@withLock
            withContext(NonCancellable) {
                store.remove(id)
                order = order.toMutableList().also { it.removeAt(index) }
                settings.saveProviderPreferences(order)
            }
        }

    suspend fun move(
        id: String,
        destination: Int,
    ) = operations.withLock {
        val order = effectiveOrder(settings.providerPreferences()).toMutableList()
        val source = order.indexOfFirst { it.id == id }
        if (source < 0 || destination !in order.indices || source == destination) return@withLock
        order.add(destination, order.removeAt(source))
        settings.saveProviderPreferences(order)
    }

    suspend fun setEnabled(
        id: String,
        enabled: Boolean,
    ) = operations.withLock {
        val order = effectiveOrder(settings.providerPreferences()).toMutableList()
        val index = order.indexOfFirst { it.id == id }
        if (index < 0 || order[index].enabled == enabled) return@withLock
        order[index] = order[index].copy(enabled = enabled)
        settings.saveProviderPreferences(order)
    }

    suspend fun searchArtwork(name: String): ArtistArtworkSearch {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty() && trimmed.encodeToByteArray().size <= 8192) { "Invalid artist artwork query" }
        val preferences = enabledProviders()
        var search = ArtistArtworkSearch(hasEnabledProviders = preferences.isNotEmpty())
        val results = mutableListOf<ArtistArtworkSearchResult>()
        var failed = false
        for (preference in preferences) {
            try {
                val (candidates, provider) = queryProvider(preference.id, ArtistArtworkQuery(artistName = trimmed))
                results += candidates.take(50).map { ArtistArtworkSearchResult(it, provider.name, provider.imageHosts) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failed = true
                report("Artist artwork provider ${preference.id} failed: ${error.message}")
            }
        }
        return search.copy(results = results, failedProviders = failed)
    }

    suspend fun search(
        providerID: String,
        query: ArtistArtworkQuery,
    ): List<ArtistArtworkCandidate> {
        val preference = effectiveOrder(settings.providerPreferences()).firstOrNull { it.id == providerID }
        if (preference?.enabled == false) return emptyList()
        return queryProvider(providerID, query).first.take(50)
    }

    /** A total 10-second deadline, off the UI dispatcher, cancelling the transport on timeout. */
    suspend fun download(
        candidate: ArtistArtworkCandidate,
        imageHosts: List<String>,
    ): ByteArray = downloadImage(candidate.imageURL, imageHosts)

    private suspend fun downloadImage(
        url: String,
        imageHosts: List<String>,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            try {
                withTimeout(10_000) { download.download(url, imageHosts) }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                // A deadline is a normal failure with a visible message, not caller cancellation.
                throw ArtistArtworkPluginException("Artist image request timed out", timeout)
            }
        }

    suspend fun resolveArtwork(
        name: String,
        artistID: String,
        register: suspend (ByteArray, ArtistArtworkSource) -> Boolean,
    ): ArtworkResolution {
        if (!automaticFetchEnabled()) return ArtworkResolution.Disabled
        val preferences = enabledProviders()
        val nameKey =
            com.amwolfstein.sistrum.domain.LibraryPolicy
                .normalizationKey(name)
        for (preference in preferences) {
            if (!automaticFetchEnabled()) return ArtworkResolution.Disabled
            val (candidates, provider) =
                try {
                    queryProvider(preference.id, ArtistArtworkQuery(artistName = name), artistID)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    report("Artist artwork provider ${preference.id} failed: ${error.message}")
                    continue
                }
            val matches =
                candidates.filter {
                    com.amwolfstein.sistrum.domain.LibraryPolicy
                        .normalizationKey(it.artistName) == nameKey
                }
            val identities = matches.map { it.musicBrainzArtistID ?: "provider:${it.externalID}" }.distinct()
            if (identities.size != 1) continue
            for (candidate in matches) {
                if (!automaticFetchEnabled()) return ArtworkResolution.Disabled
                val data =
                    try {
                        downloadImage(candidate.imageURL, provider.imageHosts)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        report("Artist artwork download failed for ${preference.id}: ${error.message}")
                        continue
                    }
                if (!automaticFetchEnabled()) return ArtworkResolution.Disabled
                val registered =
                    try {
                        register(data, ArtistArtworkSource(preference.id, candidate.sourceURL))
                    } catch (_: IllegalArgumentException) {
                        // A corrupt or undecodable image is a rejected candidate, not a fatal lookup.
                        report("Artist artwork image was invalid for ${preference.id}")
                        false
                    }
                if (registered) return ArtworkResolution.Registered
            }
        }
        return if (preferences.isEmpty()) ArtworkResolution.Skipped else ArtworkResolution.Exhausted
    }

    private suspend fun enabledProviders(): List<ArtistArtworkProviderPreference> =
        effectiveOrder(settings.providerPreferences()).filter { it.enabled }

    private suspend fun queryProvider(
        id: String,
        query: ArtistArtworkQuery,
        artistID: String? = null,
    ): Pair<List<ArtistArtworkCandidate>, ArtistArtworkProvider> {
        val provider = store.provider(id)
        if (!provider.requiresMusicBrainz) return provider.search(query) to provider
        val name = query.artistName.orEmpty().trim()
        require(query.musicBrainzArtistID != null || name.isNotEmpty()) {
            "Supply an artist name or MusicBrainz artist ID"
        }
        val artists =
            musicBrainz.artworkArtists(
                MusicBrainzArtistQuery(
                    artistId = query.musicBrainzArtistID,
                    name = name,
                ),
            )
        val candidates = mutableListOf<ArtistArtworkCandidate>()
        for (artist in artists) {
            candidates +=
                provider.search(
                    ArtistArtworkQuery(
                        artistName = artist.name,
                        musicBrainzArtistID = artist.id,
                        disambiguation = artist.disambiguation,
                        wikidataID = artist.wikidataId,
                    ),
                )
        }
        return candidates to provider
    }

    private fun effectiveOrder(saved: List<ArtistArtworkProviderPreference>): List<ArtistArtworkProviderPreference> =
        if (saved.any { it.id == WikimediaPluginId }) saved else saved + ArtistArtworkProviderPreference(WikimediaPluginId)

    enum class ArtworkResolution { Disabled, Skipped, Exhausted, Registered }
}

internal class OkHttpArtistArtworkDownload(
    private val client: OkHttpClient = DefaultClient,
    private val newCall: (OkHttpClient, Request) -> okhttp3.Call = { value, request -> value.newCall(request) },
) : ArtistArtworkImageDownload {
    override suspend fun download(
        url: String,
        imageHosts: List<String>,
    ): ByteArray {
        try {
            return kotlinx.coroutines.withTimeout(10_000) {
                kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                    val finished =
                        java.util.concurrent.atomic
                            .AtomicBoolean()
                    val active =
                        java.util.concurrent.atomic
                            .AtomicReference<okhttp3.Call?>()
                    // Exactly one handler for the whole redirect chain; a per-hop handler throws.
                    continuation.invokeOnCancellation { active.getAndSet(null)?.cancel() }

                    fun finish(block: () -> Unit) {
                        if (finished.compareAndSet(false, true)) {
                            active.set(null)
                            block()
                        }
                    }

                    fun follow(
                        target: URI,
                        redirects: Int,
                    ) {
                        try {
                            checkImageUri(target, imageHosts)
                        } catch (error: Exception) {
                            finish { continuation.resumeWith(Result.failure(error)) }
                            return
                        }
                        val request =
                            Request
                                .Builder()
                                .url(target.toASCIIString())
                                .header("User-Agent", "Sistrum/1.0")
                                .header("Accept-Encoding", "identity")
                                .build()
                        val call = newCall(client, request)
                        if (!continuation.isActive) {
                            call.cancel()
                            return
                        }
                        active.set(call)
                        // A cancel between the check above and `set` found nothing to cancel.
                        if (!continuation.isActive) {
                            call.cancel()
                            return
                        }
                        call.enqueue(
                            object : okhttp3.Callback {
                                override fun onFailure(
                                    call: okhttp3.Call,
                                    error: java.io.IOException,
                                ) {
                                    if (!continuation.isActive) return
                                    finish { continuation.resumeWith(Result.failure(error)) }
                                }

                                override fun onResponse(
                                    call: okhttp3.Call,
                                    response: okhttp3.Response,
                                ) {
                                    if (!continuation.isActive) {
                                        response.close()
                                        return
                                    }
                                    // The call stays in `active` while its body is read, so cancel aborts it.
                                    response.use {
                                        try {
                                            val location = response.header("Location")
                                            if (response.code in listOf(301, 302, 303, 307, 308) && location != null) {
                                                require(redirects < 4) { "Too many artist image redirects" }
                                                follow(target.resolve(location), redirects + 1)
                                                return
                                            }
                                            require(response.code in 200..299) { "Image request failed" }
                                            require(response.body.contentLength() <= (8 shl 20)) {
                                                "Artist image response is too large"
                                            }
                                            val bytes = response.body.byteStream().readBounded(8 shl 20)
                                            finish { continuation.resumeWith(Result.success(bytes)) }
                                        } catch (error: Exception) {
                                            finish { continuation.resumeWith(Result.failure(error)) }
                                        }
                                    }
                                }
                            },
                        )
                    }

                    follow(java.net.URI(url), 0)
                }
            }
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            throw ArtistArtworkPluginException("Artist image request timed out", timeout)
        }
    }

    private companion object {
        val DefaultClient: OkHttpClient =
            OkHttpClient
                .Builder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .build()
    }

    private fun checkImageUri(
        target: URI,
        imageHosts: List<String>,
    ) {
        require(
            target.scheme == "https" && !target.host.isNullOrEmpty() &&
                imageHosts.any { it.equals(target.host, ignoreCase = true) } &&
                target.userInfo == null && target.port == -1,
        ) { "Artist image URL is not allowed" }
    }
}

internal fun createArtistArtworkPluginService(application: com.amwolfstein.sistrum.SistrumApplication): ArtistArtworkPluginService {
    val root =
        application.filesDir
            .toPath()
            .resolve("plugins")
            .resolve("artist-artwork")
    val repository = application.libraryRepository
    return ArtistArtworkPluginService(
        store =
            AndroidArtistArtworkPluginStore(
                root = root,
                openAsset = { path -> application.assets.open("artist-artwork/$path") },
                runtime = LuaArtistArtworkRuntime(com.amwolfstein.sistrum.lyrics.OkHttpPluginHttp),
            ),
        settings = DatabaseArtistArtworkSettings(repository),
        musicBrainz = application.musicBrainz,
        download = OkHttpArtistArtworkDownload(),
    )
}
