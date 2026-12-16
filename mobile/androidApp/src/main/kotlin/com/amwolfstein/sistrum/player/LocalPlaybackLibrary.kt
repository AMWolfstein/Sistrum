package com.amwolfstein.sistrum.player

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.storage.FolderGrant
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository

/**
 * Android playback adapter over the authoritative local library. Audio paths
 * come from the SAF-derived canonical path; when the file is only reachable
 * through a persisted tree grant (scoped storage), [contentUriForPath]
 * reconstructs the document URI for the decoder's descriptor open.
 */
internal class LocalPlaybackLibrary(
    context: Context,
    private val repository: LocalLibraryRepository,
    private val artwork: DiskArtworkCache,
    private val analysis: suspend (String) -> TrackAnalysis? = { null },
) : PlaybackLibrary {
    private val resolver = context.applicationContext.contentResolver

    override suspend fun item(trackId: String): PlaybackItem? {
        val grants = runCatching { repository.folderGrants() }.getOrDefault(emptyList())
        return repository.playbackTracks(listOf(trackId)).firstOrNull()?.toItem(grants)
    }

    override suspend fun items(trackIds: List<String>): List<PlaybackItem> {
        val grants = runCatching { repository.folderGrants() }.getOrDefault(emptyList())
        return repository.playbackTracks(trackIds).map { it.toItem(grants) }
    }

    /** Swift restore trusts the library table; a revoked file fails at load time. */
    override suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> =
        repository.availablePlaybackTrackIDs(trackIds)

    override suspend fun libraryItems(offset: Int, limit: Int): List<PlaybackItem> =
        withGrants { grants -> repository.libraryTracks(offset, limit).map { it.toItem(grants) } }

    override suspend fun albumItems(albumId: String): List<PlaybackItem> =
        withGrants { grants -> repository.albumPlaybackTracks(albumId).map { it.toItem(grants) } }

    override suspend fun artistItems(artistId: String): List<PlaybackItem> =
        withGrants { grants -> repository.artistPlaybackTracks(artistId).map { it.toItem(grants) } }

    override suspend fun genreItems(genreId: String): List<PlaybackItem> =
        withGrants { grants -> repository.genrePlaybackTracks(genreId).map { it.toItem(grants) } }

    override suspend fun composerItems(composerId: String): List<PlaybackItem> =
        withGrants { grants -> repository.composerPlaybackTracks(composerId).map { it.toItem(grants) } }

    override suspend fun sampleItems(limit: Int): List<PlaybackItem> =
        withGrants { grants -> repository.samplePlaybackTracks(limit).map { it.toItem(grants) } }

    private suspend fun <T> withGrants(block: suspend (List<FolderGrant>) -> T): T {
        val grants = runCatching { repository.folderGrants() }.getOrDefault(emptyList())
        return block(grants)
    }

    private suspend fun Track.toItem(grants: List<FolderGrant>): PlaybackItem = withContext(Dispatchers.IO) {
        toPlaybackItem(
            artworkPath = artworkFileFor(artwork, artworkKey)?.absolutePath,
            audioUri = contentUriForPath(path, grants),
            analysis = analysis(id),
        )
    }

    suspend fun contentUri(path: String): String? =
        contentUriForPath(path, runCatching { repository.folderGrants() }.getOrDefault(emptyList()))

    /**
     * The stock external-storage provider maps a tree document ID plus relative
     * segments to the canonical file path. Reads are still performed through the
     * persisted grant; direct `/storage/...` paths are not opened.
     */
    fun contentUriForPath(path: String, grants: List<FolderGrant>): String? {
        val grant = grants
            .filter { LibraryPolicy.contains(it.path, path) }
            .maxByOrNull { it.path.length }
            ?: return null
        val treeUri = runCatching { Uri.parse(grant.bookmark.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
        val treeDocument = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val relative = path.removePrefix(grant.path).trimStart('/')
        val documentId = if (relative.isEmpty()) treeDocument else "$treeDocument/$relative"
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId).toString()
    }

    fun resolver(): android.content.ContentResolver = resolver
}
