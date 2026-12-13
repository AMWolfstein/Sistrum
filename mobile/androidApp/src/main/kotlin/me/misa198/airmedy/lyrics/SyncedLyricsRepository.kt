package me.misa198.airmedy.lyrics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.sync.AndroidLibrarySyncStore

/**
 * The local library is authoritative after import, but playback still falls back to the synced
 * library until T023. A track that only exists there keeps its synced embedded lyrics, cached
 * provider result and manual selection until it is imported.
 */
internal class SyncedLyricsRepository(
    private val local: LocalLibraryRepository,
    private val sync: AndroidLibrarySyncStore,
) : LyricsRepository {
    override suspend fun lyrics(trackId: String): StoredLyrics {
        val stored = local.lyrics(trackId)
        if (stored.embedded != null && stored.provider != null) return stored
        val synced = firstOrNull { sync.desktopLyrics(trackId).first() }
        // The desktop sync document may itself be a provider result. Only `embedded` and `local-*`
        // sources are local lyrics; everything else is a cached provider that a newer manual
        // selection must be allowed to replace.
        val syncedIsLocal = synced != null &&
            (synced.source == "embedded" || synced.source.startsWith("local-"))
        val syncedEmbedded = synced.takeIf { syncedIsLocal }
        val syncedProvider = synced.takeUnless { syncedIsLocal }
        val mobileProvider = if (stored.provider == null) {
            firstOrNull { sync.providerLyrics(trackId).first() }
        } else {
            null
        }
        return StoredLyrics(
            embedded = stored.embedded ?: syncedEmbedded,
            provider = stored.provider ?: mobileProvider ?: syncedProvider,
        )
    }

    /**
     * The current desktop document, then every change a sync makes to it. The first value drives the
     * first load, so a sync can never slip between reading and observing. The mobile provider cache is
     * deliberately not watched: only this app writes it, and its own writes must not reload.
     */
    override fun updates(trackId: String): Flow<Unit> =
        sync.desktopLyrics(trackId)
            .distinctUntilChanged()
            .map { }
            .catch { emit(Unit) }

    override suspend fun saveLyrics(lyric: Lyric, trackId: String, manual: Boolean) {
        if (local.trackPath(trackId) != null) {
            local.saveLyrics(lyric, trackId, manual)
        } else {
            // The local lyrics table has a foreign key to local tracks. A track still playing from
            // the sync mirror stores its selection in the sync cache until T023 imports it.
            sync.saveProviderLyrics(trackId, lyric, replace = true)
        }
    }

    override suspend fun saveFetchedLyrics(lyric: Lyric, trackId: String, query: LyricsPluginQuery): Boolean =
        if (local.trackPath(trackId) != null) {
            local.saveFetchedLyrics(lyric, trackId, query)
        } else {
            super.saveFetchedLyrics(lyric, trackId, query)
        }

    override suspend fun isManualSelection(trackId: String): Boolean =
        local.trackPath(trackId) != null && local.isManualSelection(trackId)

    override suspend fun localLyricsSettings(): LocalLyricsSettings = local.localLyricsSettings()

    override suspend fun updateLocalLyricsSettings(
        update: (LocalLyricsSettings) -> LocalLyricsSettings,
    ): LocalLyricsSettings = local.updateLocalLyricsSettings(update)

    override suspend fun trackPath(trackId: String): String? = local.trackPath(trackId)

    override suspend fun accessibleFolder(path: String): LyricsFolder? = local.accessibleFolder(path)

    override suspend fun lyricsQuery(trackId: String): LyricsPluginQuery? =
        local.lyricsQuery(trackId) ?: sync.lyricsTrack(trackId)

    private suspend fun <T> firstOrNull(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
