package com.amwolfstein.sistrum.lyrics

/** A persisted lyrics location. On Android the tree URI is the grant; path is for display. */
data class LyricsFolder(
    val path: String,
    val uri: String,
)

/** Desktop `LocalLyricsSettings`; the folder URI replaces the macOS security-scoped bookmark. */
data class LocalLyricsSettings(
    val preferLocal: Boolean = true,
    val subfolderEnabled: Boolean = false,
    val subfolderName: String = "lyrics",
    val folderEnabled: Boolean = false,
    val folder: LyricsFolder? = null,
) {
    companion object {
        fun validSubfolder(name: String): Boolean =
            name.isNotEmpty() && name != "." && !name.contains("..") &&
                !name.contains("/") && !name.contains("\\") && !name.contains('\u0000')
    }
}

/** Desktop `LyricRepository.lyrics(for:)` pair. */
data class StoredLyrics(
    val embedded: Lyric?,
    val provider: Lyric?,
)

/** The persistence side of the desktop `LyricsService` contract. */
interface LyricsRepository {
    suspend fun lyrics(trackId: String): StoredLyrics

    suspend fun saveLyrics(
        lyric: Lyric,
        trackId: String,
        manual: Boolean = false,
    )

    /** A user's explicit selection; reindex invalidation must leave it alone. */
    suspend fun isManualSelection(trackId: String): Boolean = false

    suspend fun localLyricsSettings(): LocalLyricsSettings

    suspend fun updateLocalLyricsSettings(update: (LocalLyricsSettings) -> LocalLyricsSettings): LocalLyricsSettings

    suspend fun trackPath(trackId: String): String?

    suspend fun accessibleFolder(path: String): LyricsFolder?

    suspend fun lyricsQuery(trackId: String): LyricsPluginQuery?

    /**
     * Caches an automatic provider result for the metadata it was looked up with. Returns false,
     * writing nothing, when the track changed meanwhile or the user made their own selection.
     */
    suspend fun saveFetchedLyrics(
        lyric: Lyric,
        trackId: String,
        query: LyricsPluginQuery,
    ): Boolean {
        if (isManualSelection(trackId) || lyricsQuery(trackId) != query) return false
        saveLyrics(lyric, trackId, manual = false)
        return true
    }

    /** Emits once for the current data of [trackId], then whenever a sync changes it. */
    fun updates(trackId: String): kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.flowOf(Unit)
}

/** Local sidecar and dedicated-folder reads, matching desktop `FileLocalLyricsStore`. */
interface LocalLyricsFiles {
    suspend fun read(
        path: String,
        libraryFolder: LyricsFolder?,
        settings: LocalLyricsSettings,
        formats: List<LyricsFormat>,
    ): Lyric?

    /** Writes the selected result beside the track without replacing an existing sidecar. */
    suspend fun writeSidecar(
        lyric: Lyric,
        path: String,
        libraryFolder: LyricsFolder,
        format: LyricsFormat,
    )
}
