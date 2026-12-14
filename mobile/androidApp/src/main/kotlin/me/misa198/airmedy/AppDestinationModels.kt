package me.misa198.airmedy


import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.Flow
import android.net.Uri
import androidx.compose.ui.graphics.Color
import me.misa198.airmedy.widget.PlayerWidgetSettings
import me.misa198.airmedy.widget.PlayerWidgetTheme
import me.misa198.airmedy.lastfm.LastFmStatus
import me.misa198.airmedy.lyrics.LyricsPluginSettingsAction
import me.misa198.airmedy.lyrics.LyricsPluginSettingsState
import me.misa198.airmedy.lyrics.LyricsSettings
import me.misa198.airmedy.lyrics.LyricsSource
import me.misa198.airmedy.lyrics.LyricsSearchResult
import me.misa198.airmedy.player.ArtworkCrossfadeTransition
import me.misa198.airmedy.player.EqualizerSettings
import me.misa198.airmedy.player.LivingArtworkStyle
import me.misa198.airmedy.player.NormalizationEdit
import me.misa198.airmedy.player.NormalizationSettings
import me.misa198.airmedy.player.PlaybackQueueSnapshot
import me.misa198.airmedy.player.PlaybackState
import me.misa198.airmedy.player.RepeatMode
import me.misa198.airmedy.settings.AppLanguage
import me.misa198.airmedy.settings.SettingsDefaults
import me.misa198.airmedy.sync.LibraryPlaylist
import me.misa198.airmedy.sync.LibraryTrack
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import me.misa198.airmedy.ui.screens.AlbumDetailsUiState
import me.misa198.airmedy.ui.screens.ArtistArtworkUiState
import me.misa198.airmedy.ui.screens.AlbumLayoutMode
import me.misa198.airmedy.ui.screens.AlbumSortOption
import me.misa198.airmedy.ui.screens.ArtistDetailsUiState
import me.misa198.airmedy.ui.screens.ArtistSortOption
import me.misa198.airmedy.ui.screens.ComposerDetailsUiState
import me.misa198.airmedy.ui.screens.ComposerSortOption
import me.misa198.airmedy.ui.screens.GenreDetailsUiState
import me.misa198.airmedy.ui.screens.GenreSortOption
import me.misa198.airmedy.ui.screens.HomeUiState
import me.misa198.airmedy.ui.screens.InsightPeriod
import me.misa198.airmedy.ui.screens.InsightSourceFilter
import me.misa198.airmedy.ui.screens.InsightUiState
import me.misa198.airmedy.ui.screens.LibraryAlbumsUiState
import me.misa198.airmedy.ui.screens.LibraryArtistsUiState
import me.misa198.airmedy.ui.screens.LibraryComposersUiState
import me.misa198.airmedy.ui.screens.LibraryGenresUiState
import me.misa198.airmedy.ui.screens.LibraryPlaylistsUiState
import me.misa198.airmedy.ui.screens.LibrarySearchUiState
import me.misa198.airmedy.ui.screens.LyricsSettingsUiState
import me.misa198.airmedy.ui.screens.AnalysisSettingsUiState
import me.misa198.airmedy.ui.screens.LibraryAnalysisActions
import me.misa198.airmedy.ui.screens.LibrarySettingsUiState
import me.misa198.airmedy.ui.screens.LibraryTracksUiState
import me.misa198.airmedy.ui.screens.PlaylistDetailsUiState
import me.misa198.airmedy.ui.screens.TrackSortOption
import me.misa198.airmedy.domain.LibrarySettings
import me.misa198.airmedy.domain.WatchedFolder
import me.misa198.airmedy.ui.screens.AlbumColumn
import me.misa198.airmedy.ui.screens.TrackColumn

internal data class HomeDestinationModel(
    val state: HomeUiState = HomeUiState(),
    val onTrackClick: (List<LibraryTrack>, String) -> Unit = { _, _ -> },
    val onPlayCarousel: (List<LibraryTrack>) -> Unit = {},
    val onRetry: () -> Unit = {},
)

internal data class InsightDestinationModel(
    val state: InsightUiState = InsightUiState(),
    val onLibraryPeriodSelected: (InsightPeriod) -> Unit = {},
    val onListeningPeriodSelected: (InsightPeriod) -> Unit = {},
    val onSourceSelected: (InsightSourceFilter) -> Unit = {},
    val onTrackClick: (String) -> Unit = {},
    val onRetry: () -> Unit = {},
)

internal data class LibraryTracksModel(
    val state: LibraryTracksUiState = LibraryTracksUiState(),
    val onSortColumn: (TrackColumn) -> Unit = {},
    val onResizeColumn: (TrackColumn, Float) -> Unit = { _, _ -> },
    val onMoveColumn: (TrackColumn, TrackColumn) -> Unit = { _, _ -> },
    val onToggleColumn: (TrackColumn) -> Unit = {},
    val onToggleCompact: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onTrackClick: (String) -> Unit = {},
    val onPlayAll: (Boolean) -> Unit = {},
    val onFilterQueryChange: (String) -> Unit = {},
    val onRecentTrackClick: (String) -> Unit = {},
)

internal data class LibraryArtistsModel(
    val state: LibraryArtistsUiState = LibraryArtistsUiState(),
    val onSortOptionSelected: (ArtistSortOption) -> Unit = {},
    val onToggleSortOrder: () -> Unit = {},
    val onFilterQueryChange: (String) -> Unit = {},
    val onPlay: (String, Boolean) -> Unit = { _, _ -> },
    val onTrackPlay: (String, String) -> Unit = { _, _ -> },
    val onPlayNext: (List<String>) -> Unit = {},
    val onAddToQueue: (List<String>) -> Unit = {},
    val orderedTrackIds: suspend (String) -> List<String> = { emptyList() },
)

internal data class LibraryAlbumsModel(
    val state: LibraryAlbumsUiState = LibraryAlbumsUiState(),
    val onSortOptionSelected: (AlbumSortOption) -> Unit = {},
    val onToggleSortOrder: () -> Unit = {},
    val onLayoutModeSelected: (AlbumLayoutMode) -> Unit = {},
    val onSortColumn: (AlbumColumn) -> Unit = {},
    val onResizeColumn: (AlbumColumn, Float) -> Unit = { _, _ -> },
    val onToggleColumn: (AlbumColumn) -> Unit = {},
    val onToggleCompact: () -> Unit = {},
    val onPlay: (String, Boolean) -> Unit = { _, _ -> },
    val onPlayAll: (Boolean) -> Unit = {},
    val onFilterQueryChange: (String) -> Unit = {},
    val onTrackPlay: (String, String) -> Unit = { _, _ -> },
    val onPlayDisplayed: ((List<String>, String?, Boolean) -> Unit)? = null,
    val onPlayNext: (List<String>) -> Unit = {},
    val onAddToQueue: (List<String>) -> Unit = {},
    val onAddToFavorites: (List<String>) -> Unit = {},
)

internal data class LibraryGenresModel(
    val state: LibraryGenresUiState = LibraryGenresUiState(),
    val onSortOptionSelected: (GenreSortOption) -> Unit = {},
    val onToggleSortOrder: () -> Unit = {},
    val onFilterQueryChange: (String) -> Unit = {},
    val onPlay: (String, Boolean) -> Unit = { _, _ -> },
    val onTrackPlay: (String, String) -> Unit = { _, _ -> },
    val onPlayNext: (List<String>) -> Unit = {},
    val onAddToQueue: (List<String>) -> Unit = {},
    val orderedTrackIds: suspend (String) -> List<String> = { emptyList() },
)

internal data class LibraryComposersModel(
    val state: LibraryComposersUiState = LibraryComposersUiState(),
    val onSortOptionSelected: (ComposerSortOption) -> Unit = {},
    val onToggleSortOrder: () -> Unit = {},
    val onFilterQueryChange: (String) -> Unit = {},
    val onPlay: (String, Boolean) -> Unit = { _, _ -> },
    val onTrackPlay: (String, String) -> Unit = { _, _ -> },
    val onPlayNext: (List<String>) -> Unit = {},
    val onAddToQueue: (List<String>) -> Unit = {},
    val orderedTrackIds: suspend (String) -> List<String> = { emptyList() },
)

internal data class LibraryPlaylistsModel(
    val state: LibraryPlaylistsUiState = LibraryPlaylistsUiState(),
    val availablePlaylists: List<LibraryPlaylist> = emptyList(),
    val onPlay: (String, Boolean) -> Unit = { _, _ -> },
    val onTrackPlay: (String, String) -> Unit = { _, _ -> },
    val onTrackRemove: (String, String) -> Unit = { _, _ -> },
    val onTrackMove: (String, String, String?, String?) -> Unit = { _, _, _, _ -> },
    val onPlayNext: (List<String>) -> Unit = {},
    val onAddToQueue: (List<String>) -> Unit = {},
    val onUpdate: (String, String, Uri?, Boolean) -> Unit = { _, _, _, _ -> },
    val onDelete: (String) -> Unit = {},
    val onCreate: (String, Uri?) -> Unit = { _, _ -> },
    val onCreateWithTracks: (String, Uri?, List<String>) -> Unit = { _, _, _ -> },
    val onCreateSmart: (String, me.misa198.airmedy.smart.SmartPlaylistConfig) -> Unit = { _, _ -> },
    val onUpdateSmart: (String, String, me.misa198.airmedy.smart.SmartPlaylistConfig) -> Unit = { _, _, _ -> },
    val onMembershipChange: (String, List<String>, Boolean) -> Unit = { _, _, _ -> },
    val onImport: (Uri) -> Unit = {},
    val onImportConfirm: (String) -> Unit = {},
    val onImportCancel: () -> Unit = {},
    val onExport: (playlistId: String, fileName: String) -> Unit = { _, _ -> },
    val onPin: (String) -> Unit = {},
    val onMovePinned: (String, String) -> Unit = { _, _ -> },
    val onFilterQueryChange: (String) -> Unit = {},
    val compatibleTargets: (List<String>) -> Flow<List<LibraryPlaylist>> = { flowOf(emptyList()) },
    val actionErrors: SharedFlow<String>? = null,
    val exportError: StateFlow<String?> = MutableStateFlow(null),
    val onDismissExportError: () -> Unit = {},
    val onClearError: () -> Unit = {},
)

internal data class LibrarySearchModel(
    val state: LibrarySearchUiState = LibrarySearchUiState(),
    val onQueryChange: (String) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onTrackClick: (String) -> Unit = {},
    val onAlbumPlay: (String, Boolean) -> Unit = { _, _ -> },
    val onAlbumPlayNext: (String) -> Unit = {},
    val onAlbumAddToQueue: (String) -> Unit = {},
    val onAlbumAddToFavorites: (String) -> Unit = {},
)

internal data class LibraryDetailActions(
    val albums: AlbumDetailsUiState = AlbumDetailsUiState(),
    val playlists: PlaylistDetailsUiState = PlaylistDetailsUiState(),
    val artists: ArtistDetailsUiState = ArtistDetailsUiState(),
    val genres: GenreDetailsUiState = GenreDetailsUiState(),
    val composers: ComposerDetailsUiState = ComposerDetailsUiState(),
    val onHeroColorChanged: (Color) -> Unit = {},
)

internal data class LibraryDestinationModel(
    val tracks: LibraryTracksModel = LibraryTracksModel(),
    val artists: LibraryArtistsModel = LibraryArtistsModel(),
    val albums: LibraryAlbumsModel = LibraryAlbumsModel(),
    val genres: LibraryGenresModel = LibraryGenresModel(),
    val composers: LibraryComposersModel = LibraryComposersModel(),
    val playlists: LibraryPlaylistsModel = LibraryPlaylistsModel(),
    val search: LibrarySearchModel = LibrarySearchModel(),
    val details: LibraryDetailActions = LibraryDetailActions(),
    val onEditArtistArtwork: (me.misa198.airmedy.sync.LibraryArtist) -> Unit = {},
    /** Fired when an artist details page actually opens, with that artist. */
    val onArtistOpened: (me.misa198.airmedy.sync.LibraryArtist) -> Unit = {},
)

internal data class SettingsDestinationModel(
    val accentColor: String = SettingsDefaults.AccentHex,
    val language: AppLanguage = SettingsDefaults.Language,
    val onAccentColorChanged: (String) -> Unit = {},
    val onLanguageChanged: (AppLanguage) -> Unit = {},
    val queueSize: Int = SettingsDefaults.QueueSize,
    val onQueueSizeChanged: (Int) -> Unit = {},
    val automaticUpdates: Boolean = true,
    val onAutomaticUpdatesChanged: (Boolean) -> Unit = {},
    val onCheckForUpdates: () -> Unit = {},
    val librarySettings: LibrarySettingsUiState = LibrarySettingsUiState(),
    val onAddLibraryFolder: () -> Unit = {},
    val onRemoveLibraryFolder: (WatchedFolder) -> Unit = {},
    val onRelinkLibraryFolder: (WatchedFolder) -> Unit = {},
    val onSyncLibrary: () -> Unit = {},
    val onOptimizeLibrarySearch: () -> Unit = {},
    val onCancelLibraryWork: () -> Unit = {},
    val onLibrarySettingsChanged: (LibrarySettings) -> Unit = {},
    val preventSleep: Boolean = false,
    val onPreventSleep: (Boolean) -> Unit = {},
    val vinylArtwork: Boolean = false,
    val onVinylArtwork: (Boolean) -> Unit = {},
    val livingLyricsBackground: Boolean = true,
    val onLivingLyricsBackground: (Boolean) -> Unit = {},
    val widget: PlayerWidgetSettings = PlayerWidgetSettings(),
    val onWidgetEnabled: (Boolean) -> Unit = {},
    val onWidgetTheme: (PlayerWidgetTheme) -> Unit = {},
    val libraryAnalysis: AnalysisSettingsUiState? = null,
    val libraryAnalysisActions: LibraryAnalysisActions = LibraryAnalysisActions(),
    val syncState: SyncUiState = SyncUiState(),
    val onRequestLocalNetworkAccess: () -> Unit = {},
    val onPairingQrScanned: (String) -> Boolean = { false },
    val onUnpair: () -> Unit = {},
    val onSyncScreenVisible: () -> Unit = {},
    val lastFmStatus: LastFmStatus = LastFmStatus(),
    val onLastFmConnect: () -> Unit = {},
    val onLastFmDisconnect: () -> Unit = {},
    val lyricsSettings: LyricsSettings = LyricsSettings(),
    val localLyrics: LyricsSettingsUiState = LyricsSettingsUiState(),
    val onLyricsSourceChanged: (LyricsSource) -> Unit = {},
    val onPreferLocalLyricsChanged: (Boolean) -> Unit = {},
    val onLyricsSubfolderEnabledChanged: (Boolean) -> Unit = {},
    val onLyricsSubfolderNameSaved: (String) -> Unit = {},
    val onLyricsFolderEnabledChanged: (Boolean) -> Unit = {},
    val onChooseLyricsFolder: () -> Unit = {},
    val onClearLyricsFolder: () -> Unit = {},
    val onDismissLyricsError: () -> Unit = {},
    val lyricsPluginSettings: LyricsPluginSettingsState = LyricsPluginSettingsState(),
    val onLyricsPluginAction: (LyricsPluginSettingsAction) -> Unit = {},
    val onInstallLyricsPlugin: () -> Unit = {},
    val onLyricsGlowChanged: (Boolean) -> Unit = {},
    val artistArtwork: ArtistArtworkUiState = ArtistArtworkUiState(),
    val onArtistArtworkAutomaticFetchChanged: (Boolean) -> Unit = {},
    val onArtistArtworkEnabledChanged: (String, Boolean) -> Unit = { _, _ -> },
    val onArtistArtworkMove: (String, Int) -> Unit = { _, _ -> },
    val onArtistArtworkRemove: (String) -> Unit = {},
    val onInstallArtistArtworkPlugin: () -> Unit = {},
    val crossfadeSeconds: Int = 0,
    val lastEnabledCrossfadeSeconds: Int = 4,
    val onCrossfadeSecondsChanged: (Int) -> Unit = {},
    val blendArtworkDuringCrossfade: Boolean = true,
    val onBlendArtworkDuringCrossfadeChanged: (Boolean) -> Unit = {},
    val livingArtworkBackground: Boolean = true,
    val showFullscreenQualityBadge: Boolean = true,
    val onLivingArtworkBackgroundChanged: (Boolean) -> Unit = {},
    val livingArtworkStyle: LivingArtworkStyle = LivingArtworkStyle.Mesh,
    val onLivingArtworkStyleChanged: (LivingArtworkStyle) -> Unit = {},
    val onShowFullscreenQualityBadgeChanged: (Boolean) -> Unit = {},
    val keepScreenOnForLyrics: Boolean = false,
    val onKeepScreenOnForLyricsChanged: (Boolean) -> Unit = {},
    val normalizationAvailable: Boolean = false,
    val normalization: NormalizationSettings = NormalizationSettings(),
    val onNormalizationChanged: (NormalizationEdit) -> Unit = {},
    val equalizer: EqualizerSettings = EqualizerSettings(),
    val onEqualizerEnabledChanged: (Boolean) -> Unit = {},
    val onEqualizerPresetSelected: (String) -> Unit = {},
    val onEqualizerBandChanged: (Int, Float) -> Unit = { _, _ -> },
    val autoAdvanceNotifications: Boolean = true,
    val onAutoAdvanceNotifications: (Boolean) -> Unit = {},
    val onPreamp: (Float) -> Unit = {},
    val onWidth: (Float) -> Unit = {},
    val onRename: (String, String) -> Unit = { _, _ -> },
    val onEqualizerProfileCreate: (String) -> Unit = {},
    val onEqualizerProfileReset: (String) -> Unit = {},
    val onEqualizerProfileDelete: (String) -> Unit = {},
)

internal data class AppDestinationModels(
    val home: HomeDestinationModel = HomeDestinationModel(),
    val insight: InsightDestinationModel = InsightDestinationModel(),
    val library: LibraryDestinationModel = LibraryDestinationModel(),
    val settings: SettingsDestinationModel = SettingsDestinationModel(),
)

internal data class PlaybackModel(
    val state: PlaybackState = PlaybackState.Idle,
    val queue: PlaybackQueueSnapshot = PlaybackQueueSnapshot(),
    val queueTracks: List<LibraryTrack> = emptyList(),
    val lyrics: me.misa198.airmedy.lyrics.Lyric? = null,
    val lyricsLoading: Boolean = false,
    val lyricsFailed: Boolean = false,
    val lyricsGlowEnabled: Boolean = true,
    val canFindLyrics: Boolean = true,
    val onRefreshLyrics: (String) -> Unit = {},
    val onSearchLyrics: suspend (LibraryTrack, String, String) -> List<LyricsSearchResult> = { _, _, _ -> emptyList() },
    /** Returns true when the selection saved but the optional sidecar export failed. */
    val onLyricsSelected: suspend (String, LyricsSearchResult, Boolean) -> Boolean = { _, _, _ -> false },
    val artworkCrossfade: ArtworkCrossfadeTransition? = null,
    val blendArtworkDuringCrossfade: Boolean = true,
    val livingArtworkBackground: Boolean = true,
    val livingArtworkStyle: LivingArtworkStyle = LivingArtworkStyle.Mesh,
    val showFullscreenQualityBadge: Boolean = true,
    val keepScreenOnForLyrics: Boolean = false,
    val systemVolume: Float = 0f,
    val onPrevious: () -> Unit = {},
    val onPlayPause: () -> Unit = {},
    val onNext: () -> Unit = {},
    val onSeek: (Long) -> Unit = {},
    val onQueueTrackSelected: (String) -> Unit = {},
    val onQueueReordered: (List<String>) -> Unit = {},
    val onQueueTrackRemoved: (String) -> Unit = {},
    val onShuffleChange: (Boolean) -> Unit = {},
    val onRepeatModeChange: (RepeatMode) -> Unit = {},
    val onSystemVolumeChange: (Float) -> Unit = {},
    val onMiniPlayerDismiss: () -> Unit = {},
    val onOpenMediaOutputSwitcher: () -> Unit = {},
    val onFavoriteToggle: (String, Boolean) -> Unit = { _, _ -> },
    val onTrackPlayNext: (String) -> Unit = {},
    val onTrackAddToQueue: (String) -> Unit = {},
    val onTracksPlayNext: (List<String>) -> Unit = {},
    val onTracksAddToQueue: (List<String>) -> Unit = {},
    val moodRadioEligibleTrackIds: Set<String> = emptySet(),
    val onStartMoodRadio: (String) -> Unit = {},
    val moodRadioActive: Boolean = false,
    val maxQueueSize: Int = SettingsDefaults.QueueSize,
    val onMaxQueueSizeChange: (Int) -> Unit = {},
    val onEditMetadata: (LibraryTrack) -> Unit = {},
    val onOpenFile: (LibraryTrack) -> Unit = {},
    val onShareFile: (LibraryTrack) -> Unit = {},
    val muted: Boolean = false,
    val onToggleMute: () -> Unit = {},
    val vinylArtwork: Boolean = false,
    val livingLyricsBackground: Boolean = true,
)
