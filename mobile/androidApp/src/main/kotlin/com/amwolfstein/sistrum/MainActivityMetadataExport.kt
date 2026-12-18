package com.amwolfstein.sistrum

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.media.AudioManager
import android.media.MediaRouter2
import android.media.session.MediaSession
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import com.amwolfstein.sistrum.library.playlists.FavoriteUpdates
import com.amwolfstein.sistrum.library.playlists.PlaylistExportPicker
import com.amwolfstein.sistrum.library.playlists.localFavoritesFlow
import com.amwolfstein.sistrum.library.playlists.overlayLocalFavorites
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LibraryBootstrap
import com.amwolfstein.sistrum.lyrics.AndroidLyricsService
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsAction
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsViewModel
import com.amwolfstein.sistrum.lyrics.LyricsPreferences
import com.amwolfstein.sistrum.lyrics.readBounded
import com.amwolfstein.sistrum.lyrics.readLyricsPluginArchive
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.AndroidPlaybackSession
import com.amwolfstein.sistrum.player.PlaybackLibraryEvents
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.itemOrNull
import com.amwolfstein.sistrum.player.selectPlaybackLyricsAndExport
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.settings.ThemePreferences
import com.amwolfstein.sistrum.ui.navigation.PlayerFoldOrientation
import com.amwolfstein.sistrum.ui.navigation.PlayerFoldingFeature
import com.amwolfstein.sistrum.ui.screens.AlbumDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkEditor
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkEditorViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkSettingsViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.GenreDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.InsightViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryAlbumsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryArtistsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryComposersViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryDisplayPreferences
import com.amwolfstein.sistrum.ui.screens.LibraryGenresViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsViewModel
import com.amwolfstein.sistrum.ui.screens.LibrarySearchViewModel
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryTracksViewModel
import com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshots
import com.amwolfstein.sistrum.ui.screens.LyricsLibraryViewModel
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.StorageStartupScreen
import com.amwolfstein.sistrum.ui.screens.playbackRequestFor
import com.amwolfstein.sistrum.ui.screens.toLibraryPlaylist
import com.amwolfstein.sistrum.ui.shell.PlaybackShortcutTarget
import com.amwolfstein.sistrum.ui.shell.handlePlayerShortcutKey
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import com.amwolfstein.sistrum.update.AppUpdateViewModel
import com.amwolfstein.sistrum.update.CheckForAppUpdate
import com.amwolfstein.sistrum.update.GitHubAppReleaseSource
import com.amwolfstein.sistrum.update.ReleaseChannel
import com.amwolfstein.sistrum.update.UpdateNoticePreferences
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.widget.PlayerWidgetSettings
import com.amwolfstein.sistrum.widget.PlayerWidgetStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import com.amwolfstein.sistrum.logging.SistrumLog as Log

internal fun MainActivity.exportMetadataArtwork() {
    val data = metadataEditViewModel.beginArtworkExport() ?: return
    val mime =
        runCatching {
            com.amwolfstein.sistrum.library.metadata.MetadataArtworkValidator
                .mime(data)
        }.getOrDefault("image/jpeg")
    val extension = if (mime == "image/png") "png" else "jpg"
    metadataArtworkExporter.launch(
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .setType(mime)
            .putExtra(Intent.EXTRA_TITLE, "Artwork.$extension"),
    )
}

internal fun MainActivity.exportMetadataOriginal(name: String) {
    if (!metadataEditViewModel.beginOriginalExport()) return
    metadataOriginalExporter.launch(originalDocumentIntent(name))
}

@androidx.compose.runtime.Composable
internal fun MainActivity.MetadataRecoveryPrompt() {
    val problems by (application as SistrumApplication)
        .metadataEditTransaction.recoveryProblems
        .collectAsStateWithLifecycle()
    val exportFailed by metadataEditViewModel.recoveryExportFailed.collectAsStateWithLifecycle()
    var dismissed by androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf(listOf<String>())
    }
    val paths = problems.mapNotNull { it.path }.distinct().filterNot { it in dismissed }
    if (paths.isEmpty()) return
    SistrumTheme(themeMode = ThemeMode.System) {
        com.amwolfstein.sistrum.ui.screens.MetadataRecoveryDialog(
            paths = paths,
            exportFailed = exportFailed,
            onSaveOriginal = { path ->
                metadataEditViewModel.beginRecoveryExport(path)
                metadataRecoveredExporter.launch(originalDocumentIntent(path.substringAfterLast('/')))
            },
            onDismiss = { dismissed = dismissed + paths },
        )
    }
}

internal fun MainActivity.originalDocumentIntent(name: String) =
    Intent(Intent.ACTION_CREATE_DOCUMENT)
        .setType("audio/*")
        .putExtra(Intent.EXTRA_TITLE, name)

/** Holds only the application resolver, so an export can finish after this Activity is gone. */
internal fun MainActivity.exportDocument(uri: android.net.Uri): com.amwolfstein.sistrum.library.metadata.ExportTarget {
    val resolver = applicationContext.contentResolver
    return object : com.amwolfstein.sistrum.library.metadata.ExportTarget {
        override fun output() = resolver.openOutputStream(uri, "wt") ?: error("No output stream")

        override fun input() = resolver.openInputStream(uri) ?: error("No input stream")

        override fun delete() {
            android.provider.DocumentsContract.deleteDocument(resolver, uri)
        }
    }
}
