package com.amwolfstein.sistrum.lyrics

import com.amwolfstein.sistrum.domain.LibraryError
import com.amwolfstein.sistrum.domain.LibraryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Port of the pinned desktop `LyricsService`: local sidecar, embedded tag, cached provider result,
 * then the enabled providers in the user's format order. Provider lookup itself remains T017; this
 * service only uses the existing plugin pipeline to fill the per-track cache.
 */
internal class LyricsLibraryService(
    private val repository: LyricsRepository,
    private val files: LocalLyricsFiles,
    private val plugins: LyricsPluginService? = null,
    private val report: (String, String) -> Unit = { _, _ -> },
) {
    private companion object {
        /** Shared by every instance: playback and the library screen write the same cache. */
        val cacheWrites = Mutex()
    }

    suspend fun resolve(
        trackId: String,
        force: Boolean = false,
        isCurrent: () -> Boolean = { true },
    ): Lyric? {
        val settings = repository.localLyricsSettings()
        val stored = repository.lyrics(trackId)
        if (!force && !settings.preferLocal && stored.provider != null) return stored.provider

        val formats = localFormatOrder()
        val path = repository.trackPath(trackId)
        val local =
            if (path != null) {
                files.read(path, repository.accessibleFolder(path), settings, formats) ?: stored.embedded
            } else {
                stored.embedded
            }
        if (!force && settings.preferLocal && local != null) return local
        if (!force && stored.provider != null) return stored.provider

        var provider = stored.provider
        if (plugins != null) {
            try {
                val query = repository.lyricsQuery(trackId)
                if (query != null) {
                    val result =
                        plugins
                            .fetch(query) { candidate ->
                                withContext(Dispatchers.Default) {
                                    try {
                                        PrepareLyrics(candidate.toLyric())
                                        true
                                    } catch (_: InvalidLyricsException) {
                                        false
                                    }
                                }
                            }.firstOrNull()
                    if (result != null) {
                        val lyric = result.toLyric()
                        // The lookup can be slow: a selection saved since `stored` was read wins, and a
                        // result for metadata that was reindexed meanwhile is dropped.
                        provider =
                            cacheWrites.withLock {
                                currentCoroutineContext().ensureActive()
                                if (!isCurrent()) return null
                                val current = repository.lyrics(trackId).provider
                                if (current != stored.provider) return@withLock current
                                val saved =
                                    try {
                                        repository.saveFetchedLyrics(lyric, trackId, query)
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (error: Exception) {
                                        report("lyrics fetch cache write failed", error.message.orEmpty())
                                        throw error
                                    }
                                if (saved) lyric else current
                            }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (local == null && provider == null) throw error
                report("lyrics provider lookup failed", error.message.orEmpty())
            }
        }
        return if (settings.preferLocal) local ?: provider else provider ?: local
    }

    suspend fun save(
        lyric: Lyric,
        trackId: String,
    ): Lyric {
        withContext(Dispatchers.Default) { PrepareLyrics(lyric) }
        cacheWrites.withLock { repository.saveLyrics(lyric, trackId, manual = true) }
        return lyric
    }

    /** Desktop `FindLyricsModal` save-to-file option: write the selected result beside the track. */
    suspend fun export(
        result: LyricsSearchResult,
        trackId: String,
    ) {
        val path =
            repository.trackPath(trackId)
                ?: throw LibraryException(LibraryError.UnavailableFolder)
        val folder =
            repository.accessibleFolder(path)
                ?: throw LibraryException(LibraryError.UnavailableFolder)
        val format =
            result.lyric.format
                ?: throw IllegalArgumentException("The lyric has no explicit format")
        files.writeSidecar(result.lyric, path, folder, format)
    }

    suspend fun settings(): LocalLyricsSettings = repository.localLyricsSettings()

    fun updates(trackId: String) = repository.updates(trackId)

    suspend fun updateSettings(update: (LocalLyricsSettings) -> LocalLyricsSettings): LocalLyricsSettings =
        repository.updateLocalLyricsSettings(update)

    /** The user's global format order, shared with provider ranking. */
    suspend fun localFormatOrder(): List<LyricsFormat> {
        val saved =
            try {
                plugins?.preferences()?.formats
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                report("lyrics settings load failed operation=local", error.message.orEmpty())
                null
            }
        return completedLyricsFormats(saved.orEmpty())
    }
}
