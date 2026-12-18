package com.amwolfstein.sistrum

import androidx.compose.runtime.mutableIntStateOf
import com.amwolfstein.sistrum.widget.PlayerWidgetStore
import com.amwolfstein.sistrum.widget.PlayerWidgetSettings
import com.amwolfstein.sistrum.widget.PlayerWidget
import com.amwolfstein.sistrum.ui.shell.handlePlayerShortcutKey
import com.amwolfstein.sistrum.ui.shell.PlaybackShortcutTarget
import com.amwolfstein.sistrum.update.AppUpdateViewModel
import com.amwolfstein.sistrum.update.CheckForAppUpdate
import com.amwolfstein.sistrum.update.GitHubAppReleaseSource
import com.amwolfstein.sistrum.update.ReleaseChannel
import com.amwolfstein.sistrum.update.UpdateNoticePreferences
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.layout.FoldingFeature
import com.amwolfstein.sistrum.ui.navigation.PlayerFoldingFeature
import com.amwolfstein.sistrum.ui.navigation.PlayerFoldOrientation
import android.os.Bundle
import com.amwolfstein.sistrum.logging.SistrumLog as Log
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import android.os.Build
import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.Intent
import android.net.Uri
import android.media.AudioManager
import android.media.MediaRouter2
import android.media.session.MediaSession
import android.database.ContentObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.tooling.preview.Preview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.amwolfstein.sistrum.lyrics.readBounded
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowInsetsController
import android.view.KeyEvent
import android.view.View
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.ui.theme.SistrumTheme
import com.amwolfstein.sistrum.settings.ThemePreferences
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.domain.WatchedFolder
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.AndroidPlaybackSession
import com.amwolfstein.sistrum.player.PlaybackLibraryEvents
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.player.PlaybackService
import com.amwolfstein.sistrum.player.PlaybackState
import com.amwolfstein.sistrum.player.itemOrNull
import com.amwolfstein.sistrum.player.selectPlaybackLyricsAndExport
import com.amwolfstein.sistrum.lyrics.AndroidLyricsService
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsAction
import com.amwolfstein.sistrum.lyrics.LyricsPluginSettingsViewModel
import com.amwolfstein.sistrum.lyrics.readLyricsPluginArchive
import com.amwolfstein.sistrum.lyrics.LyricsPreferences
import kotlin.math.roundToInt
import com.amwolfstein.sistrum.ui.screens.LibrarySettingsViewModel
import com.amwolfstein.sistrum.ui.screens.LyricsLibraryViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkSettingsViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkEditorViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistArtworkEditor
import com.amwolfstein.sistrum.ui.screens.LibraryTracksViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryArtistsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryAlbumsViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryDisplayPreferences
import com.amwolfstein.sistrum.ui.screens.LibraryGenresViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryComposersViewModel
import com.amwolfstein.sistrum.ui.screens.LibraryPlaylistsViewModel
import com.amwolfstein.sistrum.ui.screens.toLibraryPlaylist
import com.amwolfstein.sistrum.ui.screens.LibrarySearchViewModel
import com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshots
import com.amwolfstein.sistrum.ui.screens.playbackRequestFor
import com.amwolfstein.sistrum.ui.screens.PlaylistDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.StorageStartupScreen
import com.amwolfstein.sistrum.library.storage.BootstrapStatus
import com.amwolfstein.sistrum.library.storage.LibraryBootstrap
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.amwolfstein.sistrum.library.playlists.FavoriteUpdates
import com.amwolfstein.sistrum.library.playlists.PlaylistExportPicker
import com.amwolfstein.sistrum.library.playlists.localFavoritesFlow
import com.amwolfstein.sistrum.library.playlists.overlayLocalFavorites
import com.amwolfstein.sistrum.ui.screens.AlbumDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ArtistDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.GenreDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.ComposerDetailsViewModel
import com.amwolfstein.sistrum.ui.screens.InsightViewModel

internal fun MainActivity.updateRequestedOrientation(configuration: Configuration) {
    val orientation = appRequestedOrientation(configuration.smallestScreenWidthDp)
    if (requestedOrientation != orientation) requestedOrientation = orientation
}

/**
 * The single drain path for started work. Nothing is delivered while the
 * Activity is stopped; a pending playback restart stays queued until Ready.
 */
internal fun MainActivity.deliverStartedWork() {
    if (!activityStarted || !bootstrapReady()) return
    if (playbackRestartPending) {
        // Stays pending if Android refuses, so the next start tries again.
        runCatching { startService(Intent(this, PlaybackService::class.java)) }
            .onSuccess { playbackRestartPending = false }
    }
}

internal fun MainActivity.updateSystemBarAppearance(darkTheme: Boolean, fullScreenPlayerVisible: Boolean) {
    val lightSystemBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    val statusBarAppearance = if (darkTheme || fullScreenPlayerVisible) {
        0
    } else {
        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
    }
    val navigationBarAppearance = if (darkTheme) {
        0
    } else {
        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    }
    window.insetsController?.setSystemBarsAppearance(
        statusBarAppearance or navigationBarAppearance,
        lightSystemBars,
    )
}

internal fun MainActivity.currentSystemMusicVolume(): Float {
    val manager = getSystemService(AudioManager::class.java)
    return normalizeSystemMusicVolume(
        current = manager.getStreamVolume(AudioManager.STREAM_MUSIC),
        maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
    )
}

internal fun MainActivity.setSystemMusicVolume(volume: Float) {
    val manager = getSystemService(AudioManager::class.java)
    val maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    manager.setStreamVolume(AudioManager.STREAM_MUSIC, (maximum * volume).roundToInt(), 0)
}

internal fun MainActivity.predictSystemMusicVolumeChange(direction: Int) {
    val manager = getSystemService(AudioManager::class.java)
    val maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    systemMusicVolumeState = adjustSystemMusicVolume(systemMusicVolumeState, maximum, direction)
}

internal fun MainActivity.openMediaOutputSwitcher() {
    if (canShowSystemMediaOutputSwitcher(Build.VERSION.SDK_INT)) {
        showSystemOutputSwitcher(
            router = MediaRouter2.getInstance(this),
            sessionToken = AndroidPlaybackSession.tokenOrNull(),
        )
    }
}

internal fun MainActivity.isDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
    ThemeMode.System -> {
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
    ThemeMode.Light -> false
    ThemeMode.Dark, ThemeMode.Oled -> true
}

internal fun canShowSystemMediaOutputSwitcher(sdkInt: Int): Boolean =
    sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

internal fun normalizeSystemMusicVolume(current: Int, maximum: Int): Float =
    current.coerceIn(0, maximum.coerceAtLeast(1)).toFloat() / maximum.coerceAtLeast(1)

internal fun adjustSystemMusicVolume(current: Float, maximum: Int, direction: Int): Float =
    normalizeSystemMusicVolume(
        current = (current.coerceIn(0f, 1f) * maximum.coerceAtLeast(1)).roundToInt() + direction,
        maximum = maximum,
    )

/**
 * Android 16 QPR 1 added the session-bound overload. Reflection keeps the app
 * buildable with API 36 while using it on devices where the platform provides it.
 */
internal fun showSystemOutputSwitcher(router: MediaRouter2, sessionToken: MediaSession.Token?): Boolean {
    if (sessionToken != null) {
        val method = router.javaClass.methods.firstOrNull { candidate ->
            candidate.name == "showSystemOutputSwitcher" &&
                candidate.parameterTypes.contentEquals(arrayOf(MediaSession.Token::class.java))
        }
        if (method != null) {
            runCatching { method.invoke(router, sessionToken) as Boolean }.getOrNull()?.let { result ->
                return result
            }
        }
    }
    return router.showSystemOutputSwitcher()
}

internal fun appRequestedOrientation(smallestScreenWidthDp: Int): Int =
    if (smallestScreenWidthDp >= 600) ActivityInfo.SCREEN_ORIENTATION_USER
    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
