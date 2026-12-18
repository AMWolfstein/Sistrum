package com.amwolfstein.sistrum.library.metadata

import com.amwolfstein.sistrum.domain.ArtworkCache
import com.amwolfstein.sistrum.domain.MetadataRead
import kotlinx.coroutines.CancellationException

/**
 * The import half of the desktop scan: read tags, store one embedded picture in
 * the content-addressed cache and give the same key to the track and its album.
 * Tracks without a picture keep an empty key; the album key is then shared by
 * every track on that album that has none.
 */
internal class MetadataImporter(
    private val artwork: ArtworkCache,
    private val extractor: MetadataExtractor = TagLibMetadataExtractor(),
    private val reportArtworkError: (ScanFile, Throwable) -> Unit = { _, _ -> },
) {
    suspend fun read(file: ScanFile): MetadataRead {
        val metadata = extractor.extract(file)
        val picture = metadata.artwork ?: return metadata
        val key =
            try {
                artwork.save(picture)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The desktop reports the artwork error and still persists the
                // track: the album or the generated placeholder takes over.
                reportArtworkError(file, error)
                return metadata.copy(artwork = null)
            }
        return metadata.copy(
            track = metadata.track.copy(artworkKey = key),
            album = metadata.album.copy(artworkKey = key),
            artwork = null,
        )
    }
}
