package me.misa198.airmedy.lyrics

/** A persisted lyrics location. On Android the tree URI is the grant; path is for display. */
data class LyricsFolder(val path: String, val uri: String)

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
data class StoredLyrics(val embedded: Lyric?, val provider: Lyric?)

/** The persistence side of the desktop `LyricsService` contract. */
interface LyricsRepository {
    suspend fun lyrics(trackId: String): StoredLyrics
    suspend fun saveLyrics(lyric: Lyric, trackId: String)
    suspend fun localLyricsSettings(): LocalLyricsSettings
    suspend fun updateLocalLyricsSettings(update: (LocalLyricsSettings) -> LocalLyricsSettings): LocalLyricsSettings
    suspend fun trackPath(trackId: String): String?
    suspend fun accessibleFolder(path: String): LyricsFolder?
    suspend fun lyricsQuery(trackId: String): LyricsPluginQuery?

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
    suspend fun writeSidecar(lyric: Lyric, path: String, libraryFolder: LyricsFolder, format: LyricsFormat)
}
