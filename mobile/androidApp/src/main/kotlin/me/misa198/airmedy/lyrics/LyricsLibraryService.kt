package me.misa198.airmedy.lyrics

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
        val local = if (path != null) {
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
                    val result = plugins.fetch(query) { candidate ->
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
                        // The lookup can be slow: a selection saved since `stored` was read wins.
                        provider = cacheWrites.withLock {
                            currentCoroutineContext().ensureActive()
                            if (!isCurrent()) return null
                            val current = repository.lyrics(trackId).provider
                            if (current != stored.provider) return@withLock current
                            try {
                                repository.saveLyrics(lyric, trackId)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                report("lyrics fetch cache write failed", error.message.orEmpty())
                                throw error
                            }
                            lyric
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

    suspend fun save(lyric: Lyric, trackId: String): Lyric {
        withContext(Dispatchers.Default) { PrepareLyrics(lyric) }
        cacheWrites.withLock { repository.saveLyrics(lyric, trackId) }
        return lyric
    }

    suspend fun settings(): LocalLyricsSettings = repository.localLyricsSettings()

    fun updates(trackId: String) = repository.updates(trackId)

    suspend fun updateSettings(update: (LocalLyricsSettings) -> LocalLyricsSettings): LocalLyricsSettings =
        repository.updateLocalLyricsSettings(update)

    suspend fun selectFolder(folder: LyricsFolder): LocalLyricsSettings =
        repository.updateLocalLyricsSettings { it.copy(folder = folder) }

    /** The user's global format order, shared with provider ranking. */
    suspend fun localFormatOrder(): List<LyricsFormat> {
        val saved = try {
            plugins?.preferences()?.formats
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            report("lyrics settings load failed operation=local", error.message.orEmpty())
            null
        }
        return completedLyricsFormats(saved.orEmpty())
    }

    suspend fun playbackContent(lyric: Lyric): LyricsPlaybackContent = withContext(Dispatchers.Default) {
        PrepareLyrics(lyric)
    }
}
