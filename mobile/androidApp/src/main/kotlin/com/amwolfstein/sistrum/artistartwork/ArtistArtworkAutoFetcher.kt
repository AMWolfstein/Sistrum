package com.amwolfstein.sistrum.artistartwork

import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * The automatic artist-artwork lookup used by the open artist details page. The database write
 * re-checks the artist name, the one-shot attempt flag, the automatic-fetch setting and manual
 * precedence, so a lookup that finishes late cannot overwrite a newer choice.
 */
internal class ArtistArtworkAutoFetcher(
    private val repository: LocalLibraryRepository,
    private val service: ArtistArtworkPluginService,
    private val cache: DiskArtworkCache,
) {
    /** One lookup per artist at a time; a second open joins after the first writes its result. */
    private val artistLocks = ConcurrentHashMap<String, Mutex>()

    suspend fun ensure(
        artistID: String,
        name: String,
    ): ArtistArtworkPluginService.ArtworkResolution =
        artistLocks.computeIfAbsent(artistID) { Mutex() }.withLock {
            ensureOnce(artistID, name)
        }

    private suspend fun ensureOnce(
        artistID: String,
        name: String,
    ): ArtistArtworkPluginService.ArtworkResolution {
        val record =
            repository.artistArtwork(artistID)
                ?: return ArtistArtworkPluginService.ArtworkResolution.Skipped
        if (record.key != null || record.attempted || !service.automaticFetchEnabled()) {
            return ArtistArtworkPluginService.ArtworkResolution.Skipped
        }
        val resolution =
            service.resolveArtwork(name, artistID) { data, source ->
                val publication = cache.publish(data)
                try {
                    repository.finishArtistArtwork(
                        artistID,
                        name,
                        publication.key,
                        source.providerID,
                        source.url,
                    )
                } finally {
                    publication.release()
                }
            }
        // A completed search with no acceptable image is recorded once so it is not retried
        // on every open. The guarded write keeps a manual choice made meanwhile.
        if (resolution == ArtistArtworkPluginService.ArtworkResolution.Exhausted) {
            repository.finishArtistArtwork(artistID, name, null, null, null)
        }
        return resolution
    }
}
