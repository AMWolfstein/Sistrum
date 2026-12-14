package me.misa198.airmedy

import androidx.compose.runtime.mutableIntStateOf
import me.misa198.airmedy.widget.PlayerWidgetStore
import me.misa198.airmedy.widget.PlayerWidgetSettings
import me.misa198.airmedy.widget.PlayerWidget
import me.misa198.airmedy.ui.shell.handlePlayerShortcutKey
import me.misa198.airmedy.ui.shell.PlaybackShortcutTarget
import me.misa198.airmedy.update.AppUpdateViewModel
import me.misa198.airmedy.update.CheckForAppUpdate
import me.misa198.airmedy.update.GitHubAppReleaseSource
import me.misa198.airmedy.update.ReleaseChannel
import me.misa198.airmedy.update.UpdateNoticePreferences

import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.layout.FoldingFeature
import me.misa198.airmedy.ui.navigation.PlayerFoldingFeature
import me.misa198.airmedy.ui.navigation.PlayerFoldOrientation
import android.os.Bundle
import me.misa198.airmedy.logging.AirmedyLog as Log
import me.misa198.airmedy.library.scan.LibraryRuntimeHost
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
import me.misa198.airmedy.lyrics.readBounded
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowInsetsController
import android.view.KeyEvent
import me.misa198.airmedy.settings.ThemeMode
import me.misa198.airmedy.ui.theme.AirmedyTheme
import me.misa198.airmedy.settings.ThemePreferences
import me.misa198.airmedy.pairing.AndroidNetworkChanges
import me.misa198.airmedy.pairing.AndroidPairingClock
import me.misa198.airmedy.pairing.AndroidPairingIdGenerator
import me.misa198.airmedy.pairing.HiveMqPairingTransport
import me.misa198.airmedy.pairing.HiveMqSyncSession
import me.misa198.airmedy.pairing.MobilePairingUseCase
import me.misa198.airmedy.pairing.PairingPreferences
import me.misa198.airmedy.pairing.AndroidTrustedDesktopDiscovery
import me.misa198.airmedy.sync.AndroidSyncRuntime
import me.misa198.airmedy.sync.AndroidSyncState
import me.misa198.airmedy.sync.LibrarySyncAbortVerifier
import me.misa198.airmedy.sync.LibrarySyncClock
import me.misa198.airmedy.sync.LibrarySyncService
import me.misa198.airmedy.sync.LibraryArtist
import me.misa198.airmedy.sync.AndroidPlaylistReconciliationTransport
import me.misa198.airmedy.sync.PlaylistReconciliationClock
import me.misa198.airmedy.sync.PlaylistReconciliationCoordinator
import me.misa198.airmedy.sync.PlaylistReconciliationPublisher
import me.misa198.airmedy.sync.PlaylistSyncProtocol
import me.misa198.airmedy.sync.PlaylistReconciliationOutcome
import me.misa198.airmedy.sync.PlaylistMutationStatus
import me.misa198.airmedy.domain.WatchedFolder
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.misa198.airmedy.player.AndroidPlaybackRuntime
import me.misa198.airmedy.player.AndroidPlaybackSession
import me.misa198.airmedy.player.PlaybackLibraryEvents
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.player.PlaybackService
import me.misa198.airmedy.player.PlaybackState
import me.misa198.airmedy.player.itemOrNull
import me.misa198.airmedy.player.selectPlaybackLyricsAndExport
import me.misa198.airmedy.lastfm.LastFmService
import me.misa198.airmedy.lastfm.isLastFmAuthRoute
import me.misa198.airmedy.lyrics.AndroidLyricsService
import me.misa198.airmedy.lyrics.LyricsPluginSettingsAction
import me.misa198.airmedy.lyrics.LyricsPluginSettingsViewModel
import me.misa198.airmedy.lyrics.readLyricsPluginArchive
import me.misa198.airmedy.lyrics.LyricsPreferences
import kotlin.math.roundToInt
import me.misa198.airmedy.ui.screens.LibrarySettingsViewModel
import me.misa198.airmedy.ui.screens.LyricsLibraryViewModel
import me.misa198.airmedy.ui.screens.ArtistArtworkSettingsViewModel
import me.misa198.airmedy.ui.screens.ArtistArtworkEditorViewModel
import me.misa198.airmedy.ui.screens.ArtistArtworkEditor
import me.misa198.airmedy.ui.screens.LibraryTracksViewModel
import me.misa198.airmedy.ui.screens.LibraryArtistsViewModel
import me.misa198.airmedy.ui.screens.LibraryAlbumsViewModel
import me.misa198.airmedy.ui.screens.LibraryDisplayPreferences
import me.misa198.airmedy.ui.screens.LibraryGenresViewModel
import me.misa198.airmedy.ui.screens.LibraryComposersViewModel
import me.misa198.airmedy.ui.screens.LibraryPlaylistsViewModel
import me.misa198.airmedy.ui.screens.toLibraryPlaylist
import me.misa198.airmedy.ui.screens.LibrarySearchViewModel
import me.misa198.airmedy.ui.screens.LocalDetailSnapshots
import me.misa198.airmedy.ui.screens.playbackRequestFor
import me.misa198.airmedy.ui.screens.PlaylistDetailsViewModel
import me.misa198.airmedy.ui.screens.StorageStartupScreen
import me.misa198.airmedy.library.storage.BootstrapStatus
import me.misa198.airmedy.library.storage.LibraryBootstrap
import me.misa198.airmedy.library.playlists.AndroidPlaylistRuntime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import me.misa198.airmedy.library.playlists.FavoriteUpdates
import me.misa198.airmedy.library.playlists.PlaylistExportPicker
import me.misa198.airmedy.library.playlists.localFavoritesFlow
import me.misa198.airmedy.library.playlists.overlayLocalFavorites
import me.misa198.airmedy.ui.screens.AlbumDetailsViewModel
import me.misa198.airmedy.ui.screens.ArtistDetailsViewModel
import me.misa198.airmedy.ui.screens.GenreDetailsViewModel
import me.misa198.airmedy.ui.screens.ComposerDetailsViewModel
import me.misa198.airmedy.ui.screens.InsightViewModel

class MainActivity : ComponentActivity() {
    private val favoriteUpdates by lazy {
        FavoriteUpdates(
            localTrackIds = { ids -> AndroidPlaylistRuntime.library().availablePlaybackTrackIDs(ids) },
            updateLocal = { trackId, favorite ->
                val service = (application as LibraryRuntimeHost).libraryRuntime.service
                    ?: error("The local library is still starting")
                service.updateFavorite(trackId, favorite)
            },
        )
    }
    private val playlistExportPicker = PlaylistExportPicker(
        this,
        awaitReady = { bootstrap().status.first { it is BootstrapStatus.Ready } },
        export = { playlistId, uri -> playlistsViewModel.exportPlaylist(playlistId, uri) },
    )
    private val lyricsPluginPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val context = applicationContext
            lyricsPluginSettingsViewModel.install { readLyricsPluginArchive(context, uri) }
        }
    }

    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (bootstrapReady()) syncViewModel.setLocalNetworkAccess(currentLocalNetworkAccess())
    }
    private var libraryRelinkFolder: WatchedFolder? = null
    private val libraryFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) handleLibraryFolderPicked(uri)
    }
    private val appUpdatePreferences by lazy {
        me.misa198.airmedy.update.AppUpdatePreferences(applicationContext)
    }
    private val appUpdateViewModel: AppUpdateViewModel by viewModels {
        AppUpdateViewModel.Factory(
            CheckForAppUpdate(
                GitHubAppReleaseSource(),
                UpdateNoticePreferences(applicationContext),
                ReleaseChannel.Android,
            ),
            BuildConfig.VERSION_NAME,
            { error -> me.misa198.airmedy.logging.AirmedyLog.w("AirmedyUpdate", "Update check failed", error) },
        )
    }
    private val lyricsPluginSettingsViewModel: LyricsPluginSettingsViewModel by viewModels {
        LyricsPluginSettingsViewModel.factory((application as AirmedyApplication).lyricsPlugins)
    }
    private val lyricsLibraryViewModel: LyricsLibraryViewModel by viewModels()
    private val artistArtworkSettingsViewModel: ArtistArtworkSettingsViewModel by viewModels()
    private val artistArtworkEditorViewModel: ArtistArtworkEditorViewModel by viewModels {
        ArtistArtworkEditorViewModel.Factory(application as AirmedyApplication)
    }
    private val metadataEditViewModel: me.misa198.airmedy.ui.screens.MetadataEditViewModel by viewModels {
        me.misa198.airmedy.ui.screens.MetadataEditViewModel.Factory(application as AirmedyApplication)
    }
    private var artistArtworkEditing: LibraryArtist? = null
    private var artistArtworkLocalPickToken: Int? = null
    private val lyricsFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) lyricsLibraryViewModel.saveFolder(uri.toString())
    }
    private val artistArtworkPluginPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val bytes = try {
                readLyricsPluginArchive(applicationContext, uri)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                artistArtworkSettingsViewModel.installFailed(error)
                return@launch
            }
            artistArtworkSettingsViewModel.install(bytes)
        }
    }
    private val metadataArtworkPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            metadataEditViewModel.cancelArtworkPick()
            return@registerForActivityResult
        }
        val resolver = applicationContext.contentResolver
        metadataEditViewModel.completeArtworkPick {
            resolver.openInputStream(uri)?.use { input -> input.readBounded(32 shl 20) }
        }
    }
    private val metadataArtworkExporter = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri == null) {
            metadataEditViewModel.cancelArtworkExport()
        } else {
            metadataEditViewModel.completeArtworkExport(exportDocument(uri))
        }
    }
    private val metadataOriginalExporter = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri == null) {
            metadataEditViewModel.cancelOriginalExport()
        } else {
            metadataEditViewModel.completeOriginalExport(exportDocument(uri))
        }
    }
    private val metadataRecoveredExporter = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri == null) {
            metadataEditViewModel.cancelRecoveryExport()
        } else {
            metadataEditViewModel.completeRecoveryExport(exportDocument(uri))
        }
    }
    private val artistArtworkImagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val artist = artistArtworkEditing
        val token = artistArtworkLocalPickToken
        if (uri != null && artist != null && token != null) lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { input -> input.readBounded(32 shl 20) }
                }
                if (bytes == null) {
                    artistArtworkEditorViewModel.reportFileError(token = token)
                } else {
                    artistArtworkEditorViewModel.setLocalDraft(bytes, token)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val tooLarge = error.message?.contains("exceeds", ignoreCase = true) == true
                artistArtworkEditorViewModel.reportFileError(tooLarge = tooLarge, token = token)
            }
        }
    }
    private val reconciliationMutex = Mutex()
    private lateinit var lastFm: LastFmService
    private var syncForegroundStarted = false
    private var activityStarted = false
    /** A playback command may have stopped the service while storage was failed. */
    private var playbackRestartPending = false
    private var bootstrapWaitJob: Job? = null
    /** Undelivered pairing and Last.fm opens; saved across recreation and process death. */
    private var pendingLinks = mutableListOf<Intent>()
    private var systemMusicVolumeState by mutableFloatStateOf(0f)
    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory(ThemePreferences(applicationContext))
    }
    private val librarySettingsViewModel: LibrarySettingsViewModel by viewModels()
    private val analysisSettingsViewModel: me.misa198.airmedy.ui.screens.AnalysisSettingsViewModel by viewModels()
    private val syncViewModel: SyncViewModel by viewModels {
        val preferences = PairingPreferences(applicationContext)
        val syncSession = HiveMqSyncSession()
        SyncViewModel.Factory(
            MobilePairingUseCase(
                identityProvider = preferences,
                bindingStore = preferences,
                transport = HiveMqPairingTransport(),
                clock = AndroidPairingClock,
                ids = AndroidPairingIdGenerator,
            ),
            mqttSession = syncSession,
            discovery = AndroidTrustedDesktopDiscovery(applicationContext),
            onSyncRequest = { payload, endpoint, session -> AndroidSyncRuntime.start(applicationContext, payload, endpoint, session) },
            onPlaylistReconciliationRequest = { payload ->
                reconciliationMutex.withLock {
                AndroidSyncRuntime.awaitNoForegroundSync()
                if (!hasLocalNetworkAccess()) return@withLock
                preferences.current()?.let { desktop ->
                    AndroidSyncRuntime.initialize(applicationContext)
                    // Reconciliation opens every desktop Sync; keep this session alive with the screen
                    // off until the library plan it prepares arrives.
                    AndroidSyncRuntime.awaitPlan(applicationContext, syncSession)
                    val coordinator = PlaylistReconciliationCoordinator(
                        identityProvider = preferences,
                        clock = PlaylistReconciliationClock { System.currentTimeMillis() },
                        store = AndroidSyncRuntime.syncStore(),
                        transport = AndroidPlaylistReconciliationTransport(
                            preferences, applicationContext.filesDir, AndroidSyncRuntime.syncStore(),
                            listening = AndroidSyncRuntime.syncStore(),
                        ),
                        publisher = PlaylistReconciliationPublisher { result ->
                            val mobileId = preferences.identity().id
                            syncSession.publish(PlaylistSyncProtocol.resultTopic(desktop.desktopId, mobileId), result)
                        },
                    )
                    when (val outcome = coordinator.handle(payload, desktop)) {
                        is PlaylistReconciliationOutcome.Completed -> {
                            val rejected = outcome.results.filter { it.status == PlaylistMutationStatus.REJECTED }.map { it.mutationId }
                            AndroidSyncRuntime.syncStore().markLocalPlaylistMutationsFailed(rejected)
                            AndroidSyncRuntime.syncStore().discardLocalPlaylistsForMutations(
                                outcome.results.filter { it.status == PlaylistMutationStatus.SCOPE_CONFLICT }.map { it.mutationId },
                            )
                        }
                        // The desktop abandons Sync without a reconciliation result; no plan will follow.
                        else -> AndroidSyncRuntime.stopAwaitingPlan()
                    }
                }
                }
            },
            onBeforeUnpair = {
                LibrarySyncService.cancel(applicationContext)
                AndroidSyncRuntime.clearAll()
            },
            lastSyncedAt = preferences.lastSyncedAt,
            libraryAnalysis = AndroidSyncRuntime.syncStore().analysisProgress,
            libraryAnalysisEnabled = AndroidSyncRuntime.syncStore().libraryAnalysisEnabled,
            initialLocalNetworkAccess = currentLocalNetworkAccess(),
            onLocalNetworkAccessRevoked = { LibrarySyncService.cancel(applicationContext) },
            routes = preferences,
            syncHold = combine(AndroidSyncRuntime.state, AndroidSyncRuntime.awaitingPlanSession) { state, waiting ->
                state is AndroidSyncState.Running || waiting != null
            },
            onSyncAborted = { payload ->
                val desktop = preferences.current()
                val verifier = LibrarySyncAbortVerifier(preferences, LibrarySyncClock { System.currentTimeMillis() })
                if (desktop != null && verifier.accepts(payload, desktop)) AndroidSyncRuntime.stopAwaitingPlan()
            },
        )
    }
    private val libraryDisplayPreferences by lazy { LibraryDisplayPreferences(applicationContext) }
    private val localDetailSnapshots: LocalDetailSnapshots by lazy {
        val runtime = (application as AirmedyApplication).libraryRuntime
        LocalDetailSnapshots(
            AndroidPlaylistRuntime.library(),
            runtime.artworkCache,
            checkNotNull(runtime.service).snapshot,
            checkNotNull(runtime.service).favoriteChanges().map { },
        )
    }
    private val tracksViewModel: LibraryTracksViewModel by viewModels {
        LibraryTracksViewModel.Factory(
            localDetailSnapshots,
            AndroidPlaybackRuntime.controller(),
            libraryDisplayPreferences,
        )
    }
    private val insightViewModel: InsightViewModel by viewModels {
        val app = application as AirmedyApplication
        InsightViewModel.Factory(
            analytics = app.listening.analytics,
            listening = app.listening.repository,
            playbackController = AndroidPlaybackRuntime.controller(),
            artwork = app.libraryRuntime.artworkCache,
            libraryUpdates = checkNotNull(app.libraryRuntime.service).snapshot.map { },
            playlistChanges = AndroidPlaylistRuntime.service().changes().map { },
            desktopUpdates = PairingPreferences(applicationContext).pairedDesktop,
        )
    }
    private val artistsViewModel: LibraryArtistsViewModel by viewModels {
        LibraryArtistsViewModel.Factory(
            localDetailSnapshots,
            libraryDisplayPreferences.artistSort,
        )
    }
    private val albumsViewModel: LibraryAlbumsViewModel by viewModels {
        LibraryAlbumsViewModel.Factory(
            localDetailSnapshots,
            AndroidPlaybackRuntime.controller(),
            libraryDisplayPreferences,
        )
    }
    private val genresViewModel: LibraryGenresViewModel by viewModels {
        LibraryGenresViewModel.Factory(
            localDetailSnapshots,
            libraryDisplayPreferences.genreSort,
        )
    }
    private val composersViewModel: LibraryComposersViewModel by viewModels {
        LibraryComposersViewModel.Factory(
            localDetailSnapshots,
            libraryDisplayPreferences.composerSort,
        )
    }
    private val playlistsViewModel: LibraryPlaylistsViewModel by viewModels {
        val application = application as AirmedyApplication
        val runtime = application.libraryRuntime
        LibraryPlaylistsViewModel.Factory(
            applicationContext,
            AndroidPlaylistRuntime.service(),
            AndroidPlaylistRuntime.library(),
            AndroidPlaylistRuntime.artwork(),
            { runtime.service },
            checkNotNull(runtime.service).favoriteChanges(),
            checkNotNull(runtime.service).snapshot,
        )
    }
    private val searchViewModel: LibrarySearchViewModel by viewModels {
        val runtime = (application as AirmedyApplication).libraryRuntime
        val library = AndroidPlaylistRuntime.library()
        LibrarySearchViewModel.Factory(
            searchService = me.misa198.airmedy.library.search.LocalSearchService(
                library,
                AndroidPlaylistRuntime.repository(),
            ),
            library = library,
            playlistPreviews = AndroidPlaylistRuntime.service(),
            artwork = runtime.artworkCache,
            libraryUpdates = checkNotNull(runtime.service).snapshot,
            playlistChanges = AndroidPlaylistRuntime.service().changes().map { },
            favoriteChanges = checkNotNull(runtime.service).favoriteChanges().map { },
        )
    }
    private val albumDetailsViewModel: AlbumDetailsViewModel by viewModels {
        AlbumDetailsViewModel.Factory(localDetailSnapshots, AndroidPlaybackRuntime.controller())
    }
    private val playlistDetailsViewModel: PlaylistDetailsViewModel by viewModels {
        val application = application as AirmedyApplication
        val runtime = application.libraryRuntime
        PlaylistDetailsViewModel.Factory(
            AndroidPlaylistRuntime.service(),
            AndroidPlaylistRuntime.library(),
            AndroidPlaylistRuntime.artwork(),
            AndroidPlaybackRuntime.controller(),
            checkNotNull(runtime.service).favoriteChanges(),
            checkNotNull(runtime.service).snapshot,
        )
    }
    private val artistDetailsViewModel: ArtistDetailsViewModel by viewModels {
        ArtistDetailsViewModel.Factory(localDetailSnapshots, AndroidPlaybackRuntime.controller())
    }
    private val genreDetailsViewModel: GenreDetailsViewModel by viewModels {
        GenreDetailsViewModel.Factory(localDetailSnapshots, AndroidPlaybackRuntime.controller())
    }
    private val composerDetailsViewModel: ComposerDetailsViewModel by viewModels {
        ComposerDetailsViewModel.Factory(localDetailSnapshots, AndroidPlaybackRuntime.controller())
    }

    private val networkChanges by lazy {
        AndroidNetworkChanges(
            applicationContext,
            onChange = { syncViewModel.onNetworkAvailable() },
            onLost = { syncViewModel.onNetworkLost() },
        )
    }

    override fun onStart() {
        super.onStart()
        activityStarted = true
        deliverStartedWork()
        if (bootstrapReady()) {
            startSyncForegroundWork()
        } else if (bootstrapWaitJob == null) {
            bootstrapWaitJob = lifecycleScope.launch {
                bootstrap().status.collect { if (it is BootstrapStatus.Ready) startSyncForegroundWork() }
            }
        }
    }

    override fun onStop() {
        activityStarted = false
        bootstrapWaitJob?.cancel()
        bootstrapWaitJob = null
        if (syncForegroundStarted) {
            networkChanges.stop()
            syncViewModel.onAppBackground()
            syncForegroundStarted = false
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (bootstrapReady()) syncViewModel.setLocalNetworkAccess(currentLocalNetworkAccess())
        // Android may have refused a foreground start while the app was away
        // (for example after a WorkManager scan). Resume is the user-visible
        // moment where a foreground start is allowed again.
        (application as? LibraryRuntimeHost)?.libraryRuntime?.analysis?.let { analysis ->
            lifecycleScope.launch { analysis.retryForeground() }
        }
    }

    private fun bootstrap(): LibraryBootstrap = (application as AirmedyApplication).bootstrap

    private fun bootstrapReady(): Boolean = bootstrap().status.value is BootstrapStatus.Ready

    /** Test-only view of links still waiting for the Ready state. */
    internal fun pendingLinkCount(): Int = pendingLinks.size

    private fun startSyncForegroundWork() {
        if (syncForegroundStarted) return
        syncForegroundStarted = true
        syncViewModel.onAppForeground()
        networkChanges.start()
    }

    private fun currentLocalNetworkAccess(): LocalNetworkAccess = localNetworkAccessState(
        granted = hasLocalNetworkAccess(),
        requested = getPreferences(MODE_PRIVATE).getBoolean("local_network_requested", false),
        showRationale = Build.VERSION.SDK_INT >= 37 && shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK),
    )

    private fun requestLocalNetworkAccess() {
        if (Build.VERSION.SDK_INT < 37) return
        val access = currentLocalNetworkAccess()
        syncViewModel.setLocalNetworkAccess(access)
        when (access) {
            LocalNetworkAccess.Granted -> Unit
            LocalNetworkAccess.Required -> {
                getPreferences(MODE_PRIVATE).edit { putBoolean("local_network_requested", true) }
                localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
            LocalNetworkAccess.Settings -> startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
            )
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(me.misa198.airmedy.settings.AppLocale.wrap(newBase))
    }

    /** Keyboard shortcuts reach here only from this window: dialogs and sheets keep their own keys. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (bootstrapReady() && handlePlayerShortcutKey(event, window.currentFocus?.onCheckIsTextEditor() == true, shortcutTarget)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private var searchRequests by mutableIntStateOf(0)
    private val shortcutTarget by lazy {
        PlaybackShortcutTarget(
            controller = AndroidPlaybackRuntime.controller(),
            stepSystemVolume = { direction ->
                getSystemService(AudioManager::class.java).adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    0,
                )
                systemMusicVolumeState = currentSystemMusicVolume()
            },
            openSearch = { searchRequests++ },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        libraryRelinkFolder = savedInstanceState.restoredLibraryRelinkTarget()
        lastFm = (application as AirmedyApplication).lastFm
        pendingLinks = if (savedInstanceState == null) {
            // A fresh create is a new open. A recreated Activity receives the
            // same launch intent again and must not treat it as another one.
            mutableListOf<Intent>().also { addPendingLink(it, intent) }
        } else {
            savedInstanceState.getParcelableArrayList<Intent>(PendingLinksKey)
                ?.toMutableList()
                ?: mutableListOf()
        }
        updateRequestedOrientation(resources.configuration)
        // Start the restore once per Activity create; the service does not need
        // the database to be open, only the app-scoped instance.
        startService(Intent(this, PlaybackService::class.java))
        // Redraws the widget after a language change, off the main thread.
        PlayerWidget.refresh(applicationContext)
        systemMusicVolumeState = currentSystemMusicVolume()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NotificationPermissionRequest)
        }
        // Intent and service work is driven by bootstrap state, not by Compose,
        // so it also runs when the failure screen is composed or the activity
        // was recreated while startup was pending.
        lifecycleScope.launch {
            bootstrap().status.collect { status ->
                if (status is BootstrapStatus.Failed) playbackRestartPending = true
                if (status is BootstrapStatus.Ready) deliverStartedWork()
            }
        }
        setContent {
            val bootstrapStatus by (application as AirmedyApplication).bootstrap.status.collectAsStateWithLifecycle()
            if (bootstrapStatus !is BootstrapStatus.Ready) {
                AirmedyTheme(themeMode = ThemeMode.System) {
                    StorageStartupScreen(
                        status = bootstrapStatus,
                        onRetry = { (application as AirmedyApplication).bootstrap.retry() },
                    )
                }
                return@setContent
            }
            MetadataRecoveryPrompt()
            val appUpdate by appUpdateViewModel.update.collectAsStateWithLifecycle()
            val automaticUpdateChecks by appUpdatePreferences.automaticChecks
                .collectAsStateWithLifecycle(initialValue = null)
            LaunchedEffect(Unit) {
                me.misa198.airmedy.settings.PreferenceStorage.failedSaves.collect {
                    android.widget.Toast.makeText(this@MainActivity, R.string.settings_save_failed, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            LaunchedEffect(Unit) {
                me.misa198.airmedy.update.startupUpdateCheck(
                    automaticChecks = appUpdatePreferences.automaticChecks,
                    production = BuildConfig.FLAVOR == "prod",
                    check = appUpdateViewModel::checkOnce,
                )
            }
            val windowInfo = remember(this@MainActivity) {
                WindowInfoTracker.getOrCreate(this@MainActivity).windowLayoutInfo(this@MainActivity)
            }.collectAsStateWithLifecycle(initialValue = WindowLayoutInfo(emptyList()))
            val playerFolds = remember(windowInfo.value) {
                windowInfo.value.displayFeatures.filterIsInstance<FoldingFeature>().map { fold ->
                    PlayerFoldingFeature(
                        fold.bounds.left, fold.bounds.top, fold.bounds.right, fold.bounds.bottom,
                        if (fold.orientation == FoldingFeature.Orientation.HORIZONTAL) PlayerFoldOrientation.Horizontal else PlayerFoldOrientation.Vertical,
                        fold.state == FoldingFeature.State.HALF_OPENED,
                        fold.isSeparating,
                        fold.occlusionType == FoldingFeature.OcclusionType.FULL,
                    )
                }
            }
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val lastFmStatus by lastFm.status.collectAsStateWithLifecycle()
            val syncUiState by syncViewModel.uiState.collectAsStateWithLifecycle()
            val activePage = uiState.currentPage
            val activeDestination = uiState.selectedDestination
            val pluginSettings by lyricsPluginSettingsViewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(activePage) {
                if (activePage == AppStackPage.SettingsLyrics) {
                    lyricsPluginSettingsViewModel.dispatch(LyricsPluginSettingsAction.Reload)
                }
            }
            val librarySnapshot by localDetailSnapshots.state.collectAsStateWithLifecycle()
            val localFavorites by remember {
                val runtime = (application as AirmedyApplication).libraryRuntime
                localFavoritesFlow(AndroidPlaylistRuntime.library(), checkNotNull(runtime.service))
            }.collectAsStateWithLifecycle(initialValue = emptyMap())
            val allTracks = remember(librarySnapshot, localFavorites) {
                overlayLocalFavorites(librarySnapshot?.tracks.orEmpty(), localFavorites)
            }
            // Null until the analysis service has loaded; only a true switch
            // offers the action.
            val libraryAnalysisEnabled by remember {
                (application as? LibraryRuntimeHost)?.libraryRuntime?.analysisEnabled
                    ?: kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)
            }.collectAsStateWithLifecycle()
            // Desktop decides the action from the global analysis switch, not
            // from each track's analysis result. A track added in this session
            // therefore exposes Mood Radio immediately.
            val moodRadioEligibleTrackIds = androidx.compose.runtime.remember(localFavorites, libraryAnalysisEnabled) {
                me.misa198.airmedy.ui.components.moodRadioActionTrackIds(
                    localFavorites,
                    libraryAnalysisEnabled == true,
                )
            }
            val homeUiState by if (activeDestination == AppDestination.Home && activePage == AppStackPage.Root) {
                tracksViewModel.homeUiState.collectAsStateWithLifecycle()
            } else {
                // AnimatedContent keeps the old page composed until its slide-out completes.
                // Preserve its last state without keeping every inactive flow subscribed.
                remember { mutableStateOf(tracksViewModel.homeUiState.value) }
            }
            val tracksUiState by if (
                activeDestination == AppDestination.Library &&
                (activePage == AppStackPage.Root || activePage == AppStackPage.LibraryTracks ||
                    activePage == AppStackPage.LibraryRecentlyAdded)
            ) {
                tracksViewModel.uiState.collectAsStateWithLifecycle()
            } else {
                remember { mutableStateOf(tracksViewModel.uiState.value) }
            }
            val analyticsShown = activeDestination == AppDestination.Insight ||
                (activeDestination == AppDestination.Home && uiState.homeAnalytics)
            val insightUiState by if (analyticsShown && activePage == AppStackPage.Root) insightViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(insightViewModel.uiState.value) }
            val artistsUiState by if (activePage == AppStackPage.LibraryArtists) artistsViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(artistsViewModel.uiState.value) }
            val albumsUiState by if (activePage == AppStackPage.LibraryAlbums) albumsViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(albumsViewModel.uiState.value) }
            val genresUiState by if (activePage == AppStackPage.LibraryGenres) genresViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(genresViewModel.uiState.value) }
            val composersUiState by if (activePage == AppStackPage.LibraryComposers) composersViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(composersViewModel.uiState.value) }
            val playlistsUiState by playlistsViewModel.uiState.collectAsStateWithLifecycle()
            val allPlaylists = playlistsUiState.allPlaylists.map { it.toLibraryPlaylist() }
            val searchUiState by if (activePage == AppStackPage.LibrarySearch) searchViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(searchViewModel.uiState.value) }
            val albumDetailsUiState by if (activePage == AppStackPage.AlbumDetails) albumDetailsViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(albumDetailsViewModel.uiState.value) }
            // The smart editor and Play/Shuffle shortcuts read this state from
            // other pages too, so it stays observed instead of keeping a stale
            // first snapshot.
            val playlistDetailsUiState by playlistDetailsViewModel.uiState.collectAsStateWithLifecycle()
            val artistDetailsUiState by if (activePage == AppStackPage.ArtistDetails) artistDetailsViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(artistDetailsViewModel.uiState.value) }
            val genreDetailsUiState by if (activePage == AppStackPage.GenreDetails) genreDetailsViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(genreDetailsViewModel.uiState.value) }
            val composerDetailsUiState by if (activePage == AppStackPage.ComposerDetails) composerDetailsViewModel.uiState.collectAsStateWithLifecycle() else remember { mutableStateOf(composerDetailsViewModel.uiState.value) }
            val librarySettingsUiState by if (activePage == AppStackPage.SettingsLibrary) {
                librarySettingsViewModel.uiState.collectAsStateWithLifecycle()
            } else {
                remember { mutableStateOf(librarySettingsViewModel.uiState.value) }
            }
            val analysisSettingsUiState by if (activePage == AppStackPage.SettingsLibrary) {
                analysisSettingsViewModel.uiState.collectAsStateWithLifecycle()
            } else {
                remember { mutableStateOf(analysisSettingsViewModel.uiState.value) }
            }
            val playbackController = AndroidPlaybackRuntime.controller()
            val playbackPreferences = remember { me.misa198.airmedy.player.PlaybackPreferences(applicationContext) }
            val normalizationPreferences = remember { me.misa198.airmedy.player.NormalizationPreferences(applicationContext) }
            val equalizerPreferences = remember { me.misa198.airmedy.player.EqualizerPreferences(applicationContext) }
            val lyricsPreferences = remember { LyricsPreferences(applicationContext) }
            val lyricsLibrary = AndroidSyncRuntime.syncStore()
            val lyricsService = remember(lyricsLibrary) {
                val localRepository = me.misa198.airmedy.library.storage.LocalLibraryRepository(
                    (application as AirmedyApplication).storage.database,
                )
                AndroidLyricsService(
                    lyricsLibrary,
                    (application as AirmedyApplication).lyricsPlugins,
                    localRepository::lyricsQuery,
                )
            }
            val preferenceScope = rememberCoroutineScope()
            val crossfadeSettings by playbackPreferences.settings.collectAsStateWithLifecycle(
                initialValue = me.misa198.airmedy.player.CrossfadeSettings(0, 4, true),
            )
            val livingArtworkBackground by playbackPreferences.livingArtworkBackground.collectAsStateWithLifecycle(initialValue = true)
            val livingArtworkStyle by playbackPreferences.livingArtworkStyle.collectAsStateWithLifecycle(
                initialValue = me.misa198.airmedy.player.LivingArtworkStyle.Mesh,
            )
            val showFullscreenQualityBadge by playbackPreferences.showFullscreenQualityBadge.collectAsStateWithLifecycle(initialValue = true)
            val keepScreenOnForLyrics by playbackPreferences.keepScreenOnForLyrics.collectAsStateWithLifecycle(initialValue = false)
            val preventSleep by playbackPreferences.preventSleep.collectAsStateWithLifecycle(initialValue = null)
            val vinylArtwork by playbackPreferences.vinylArtwork.collectAsStateWithLifecycle(initialValue = false)
            val livingLyricsBackground by playbackPreferences.livingLyricsBackground.collectAsStateWithLifecycle(initialValue = true)
            val widgetSettings by remember { PlayerWidgetStore(applicationContext).settings }
                .collectAsStateWithLifecycle(initialValue = PlayerWidgetSettings())
            val muted by playbackController.muted.collectAsStateWithLifecycle()
            val normalizationSettings by normalizationPreferences.settings.collectAsStateWithLifecycle(
                initialValue = me.misa198.airmedy.player.NormalizationSettings(),
            )
            val equalizerSettings by equalizerPreferences.settings.collectAsStateWithLifecycle(
                initialValue = me.misa198.airmedy.player.EqualizerSettings(),
            )
            val savedLyricsSettings by lyricsPreferences.settings.collectAsStateWithLifecycle(initialValue = null)
            val lyricsSettings = savedLyricsSettings ?: me.misa198.airmedy.lyrics.LyricsSettings()
            val localLyricsSettings by lyricsLibraryViewModel.uiState.collectAsStateWithLifecycle()
            val artistArtworkSettings by artistArtworkSettingsViewModel.uiState.collectAsStateWithLifecycle()
            val artistArtworkEditorState by artistArtworkEditorViewModel.uiState.collectAsStateWithLifecycle()
            val metadataEditState by metadataEditViewModel.uiState.collectAsStateWithLifecycle()
            LaunchedEffect(metadataEditState.saved) {
                if (metadataEditState.saved) {
                    metadataEditViewModel.reset()
                }
            }
            var artistArtworkEditorVisible by remember { mutableStateOf(false) }
            LaunchedEffect(artistArtworkEditorState.saved) {
                if (artistArtworkEditorState.saved) {
                    artistArtworkEditorVisible = false
                    artistArtworkEditing = null
                    artistArtworkEditorViewModel.reset()
                    artistArtworkSettingsViewModel.reload()
                }
            }
            // Desktop gates normalization on the local "Analyze library" setting
            // and restores it as `saved && analysisEnabled`. Null means the
            // analysis service has not loaded yet, so nothing is cleared.
            val normalizationAvailable = libraryAnalysisEnabled == true
            LaunchedEffect(libraryAnalysisEnabled) {
                if (libraryAnalysisEnabled == false) normalizationPreferences.disable()
            }
            LaunchedEffect(uiState.language, uiState.languageLoaded) {
                // API 33+ recreates the Activity itself when the app locale changes.
                if (!uiState.languageLoaded || me.misa198.airmedy.settings.AppLocale.usesPlatformLocale) {
                    return@LaunchedEffect
                }
                // Compare before caching: on API 31/32 attach had no cache, so
                // a persisted language needs one recreate to apply its resources.
                val matches = me.misa198.airmedy.settings.AppLocale
                    .currentLocaleMatches(this@MainActivity, uiState.language)
                me.misa198.airmedy.settings.AppLocale.remember(uiState.language)
                if (!matches) recreate()
            }
            val playbackState by playbackController.state.collectAsStateWithLifecycle()
            val playbackQueue by playbackController.queue.collectAsStateWithLifecycle()
            val playbackMaxQueueSize by playbackController.maxQueueSize.collectAsStateWithLifecycle()
            val moodRadioActive by playbackController.moodRadioActive.collectAsStateWithLifecycle()
            val artworkCrossfade by playbackController.artworkCrossfade.collectAsStateWithLifecycle()
            val playbackLyrics by playbackController.lyrics.collectAsStateWithLifecycle(
                initialValue = me.misa198.airmedy.player.PlaybackLyricsState(),
            )
            val currentPlaybackTrackId = playbackState.itemOrNull()?.trackId
            val lyrics = playbackLyrics.lyric.takeIf { playbackLyrics.trackId == currentPlaybackTrackId }
            val lyricsLoading = playbackLyrics.loading ||
                (currentPlaybackTrackId != null && playbackLyrics.trackId != currentPlaybackTrackId)
            val lyricsFailed = playbackLyrics.failed && playbackLyrics.trackId == currentPlaybackTrackId
            DisposableEffect(Unit) {
                val volumeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        systemMusicVolumeState = currentSystemMusicVolume()
                    }
                }
                contentResolver.registerContentObserver(
                    Settings.System.CONTENT_URI,
                    true,
                    volumeObserver,
                )
                onDispose { contentResolver.unregisterContentObserver(volumeObserver) }
            }
            var isFullScreenPlayerVisible by remember { mutableStateOf(false) }
            LaunchedEffect(viewModel) {
                viewModel.effects.collect { effect ->
                    when (effect) {
                        is AppEffect.OpenExternalUrl -> {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(effect.url)))
                        }
                        AppEffect.RecreateForLanguage -> recreate()
                        is AppEffect.ResetPoppedPage -> when (effect.page) {
                            AppStackPage.LibrarySearch -> searchViewModel.clear()
                            AppStackPage.LibraryTracks -> tracksViewModel.setFilterQuery("")
                            AppStackPage.LibraryArtists -> artistsViewModel.setFilterQuery("")
                            AppStackPage.LibraryAlbums -> albumsViewModel.setFilterQuery("")
                            AppStackPage.LibraryGenres -> genresViewModel.setFilterQuery("")
                            AppStackPage.LibraryComposers -> composersViewModel.setFilterQuery("")
                            else -> Unit
                        }
                    }
                }
            }
            LaunchedEffect(playlistsViewModel) {
                playlistsViewModel.createdPlaylistIds.collect { playlistId ->
                    viewModel.dispatch(AppIntent.OpenPlaylistDetails(playlistId))
                }
            }
            val darkTheme = isDarkTheme(uiState.themeMode)
            SideEffect {
                updateSystemBarAppearance(darkTheme, isFullScreenPlayerVisible)
            }
            val destinations = AppDestinationModels(
                home = HomeDestinationModel(
                    homeUiState,
                    tracksViewModel::playHomeTrack,
                    tracksViewModel::playCarousel,
                    tracksViewModel::retry,
                ),
                insight = InsightDestinationModel(
                    state = insightUiState,
                    onLibraryPeriodSelected = insightViewModel::setLibraryPeriod,
                    onListeningPeriodSelected = insightViewModel::setListeningPeriod,
                    onSourceSelected = insightViewModel::setSourceFilter,
                    onTrackClick = insightViewModel::playTopTrack,
                    onRetry = insightViewModel::retry,
                ),
                library = LibraryDestinationModel(
                    tracks = LibraryTracksModel(
                        state = tracksUiState,
                        onSortColumn = tracksViewModel::sortByColumn,
                        onResizeColumn = tracksViewModel::resizeColumn,
                        onMoveColumn = tracksViewModel::moveColumn,
                        onToggleColumn = tracksViewModel::toggleColumn,
                        onToggleCompact = tracksViewModel::toggleCompact,
                        onRetry = tracksViewModel::retry,
                        onTrackClick = tracksViewModel::playTrack,
                        onPlayAll = tracksViewModel::playAll,
                        onFilterQueryChange = tracksViewModel::setFilterQuery,
                        onRecentTrackClick = tracksViewModel::playRecentTrack,
                    ),
                    artists = LibraryArtistsModel(
                        state = artistsUiState,
                        onSortOptionSelected = artistsViewModel::setSortOption,
                        onToggleSortOrder = artistsViewModel::toggleSortOrder,
                        onFilterQueryChange = artistsViewModel::setFilterQuery,
                        onPlay = artistDetailsViewModel::play,
                        onTrackPlay = artistDetailsViewModel::playTrack,
                        onPlayNext = playbackController::playNext,
                        onAddToQueue = playbackController::append,
                        orderedTrackIds = artistDetailsViewModel::orderedTrackIds,
                    ),
                    albums = LibraryAlbumsModel(
                        state = albumsUiState,
                        onSortOptionSelected = albumsViewModel::setSortOption,
                        onToggleSortOrder = albumsViewModel::toggleSortOrder,
                        onLayoutModeSelected = albumsViewModel::setLayoutMode,
                        onSortColumn = albumsViewModel::sortByColumn,
                        onResizeColumn = albumsViewModel::resizeColumn,
                        onToggleColumn = albumsViewModel::toggleColumn,
                        onToggleCompact = albumsViewModel::toggleCompact,
                        onPlay = albumDetailsViewModel::play,
                        onPlayAll = albumsViewModel::playAll,
                        onFilterQueryChange = albumsViewModel::setFilterQuery,
                        onTrackPlay = albumDetailsViewModel::playTrack,
                        onPlayDisplayed = albumDetailsViewModel::playDisplayed,
                        onPlayNext = playbackController::playNext,
                        onAddToQueue = playbackController::append,
                        onAddToFavorites = { trackIds ->
                            preferenceScope.launch {
                                favoriteUpdates.setAll(trackIds, true)
                            }
                        },
                    ),
                    genres = LibraryGenresModel(
                        state = genresUiState,
                        onSortOptionSelected = genresViewModel::setSortOption,
                        onToggleSortOrder = genresViewModel::toggleSortOrder,
                        onFilterQueryChange = genresViewModel::setFilterQuery,
                        onPlay = genreDetailsViewModel::play,
                        onTrackPlay = genreDetailsViewModel::playTrack,
                        onPlayNext = playbackController::playNext,
                        onAddToQueue = playbackController::append,
                        orderedTrackIds = genreDetailsViewModel::orderedTrackIds,
                    ),
                    composers = LibraryComposersModel(
                        state = composersUiState,
                        onSortOptionSelected = composersViewModel::setSortOption,
                        onToggleSortOrder = composersViewModel::toggleSortOrder,
                        onFilterQueryChange = composersViewModel::setFilterQuery,
                        onPlay = composerDetailsViewModel::play,
                        onTrackPlay = composerDetailsViewModel::playTrack,
                        onPlayNext = playbackController::playNext,
                        onAddToQueue = playbackController::append,
                        orderedTrackIds = composerDetailsViewModel::orderedTrackIds,
                    ),
                    playlists = LibraryPlaylistsModel(
                        state = playlistsUiState,
                        availablePlaylists = allPlaylists,
                        onPlay = playlistDetailsViewModel::play,
                        onTrackPlay = playlistDetailsViewModel::playTrack,
                        onTrackRemove = playlistDetailsViewModel::removeTrack,
                        onTrackMove = playlistDetailsViewModel::moveTrack,
                        onPlayNext = playbackController::playNext,
                        onAddToQueue = playbackController::append,
                        onUpdate = playlistsViewModel::updatePlaylist,
                        onDelete = playlistsViewModel::deletePlaylist,
                        onCreate = playlistsViewModel::createPlaylist,
                        onCreateWithTracks = { name, artwork, trackIds -> playlistsViewModel.createPlaylist(name, artwork, trackIds) },
                        onCreateSmart = playlistsViewModel::createSmartPlaylist,
                        onUpdateSmart = playlistsViewModel::updateSmartRules,
                        onMembershipChange = playlistsViewModel::changePlaylistMembership,
                        onImport = playlistsViewModel::previewImport,
                        onImportConfirm = playlistsViewModel::confirmImport,
                        onImportCancel = playlistsViewModel::cancelImport,
                        onExport = playlistExportPicker::pick,
                        onPin = playlistsViewModel::togglePinned,
                        onMovePinned = playlistsViewModel::movePinned,
                        onFilterQueryChange = playlistsViewModel::setFilterQuery,
                        compatibleTargets = playlistsViewModel::compatiblePlaylistUpdates,
                        actionErrors = playlistsViewModel.actionErrors,
                        exportError = playlistsViewModel.exportError,
                        onDismissExportError = playlistsViewModel::clearExportError,
                        onClearError = playlistsViewModel::clearError,
                    ),
                    search = LibrarySearchModel(
                        state = searchUiState,
                        onQueryChange = searchViewModel::setQuery,
                        onRetry = searchViewModel::retry,
                        onTrackClick = { trackId ->
                            playbackRequestFor(searchUiState.tracks, trackId)?.let(playbackController::play)
                        },
                        onAlbumPlay = { albumId, shuffle ->
                            searchViewModel.loadAlbumTracks(albumId) { tracks ->
                                val request = PlaybackRequest(tracks.map { it.id }, 0)
                                if (shuffle) playbackController.shuffle(request) else playbackController.play(request)
                            }
                        },
                        onAlbumPlayNext = { albumId ->
                            searchViewModel.loadAlbumTracks(albumId) { tracks ->
                                playbackController.playNext(tracks.map { it.id })
                            }
                        },
                        onAlbumAddToQueue = { albumId ->
                            searchViewModel.loadAlbumTracks(albumId) { tracks ->
                                playbackController.append(tracks.map { it.id })
                            }
                        },
                        onAlbumAddToFavorites = { albumId ->
                            searchViewModel.loadAlbumTracks(albumId) { tracks ->
                                preferenceScope.launch {
                                    favoriteUpdates.setAll(tracks.map { it.id }, true)
                                }
                            }
                        },
                    ),
                    details = LibraryDetailActions(
                        albums = albumDetailsUiState,
                        playlists = playlistDetailsUiState,
                        artists = artistDetailsUiState,
                        genres = genreDetailsUiState,
                        composers = composerDetailsUiState,
                    ),
                    onEditArtistArtwork = { artist ->
                        artistArtworkEditing = artist
                        artistArtworkEditorViewModel.open(artist.name)
                        artistArtworkEditorVisible = true
                    },
                    onArtistOpened = { artist ->
                        artistArtworkSettingsViewModel.ensureAutomaticArtwork(artist.id, artist.name)
                    },
                ),
                settings = SettingsDestinationModel(
                    accentColor = uiState.accentColor,
                    language = uiState.language,
                    onAccentColorChanged = { hex -> viewModel.dispatch(AppIntent.SetAccentColor(hex)) },
                    onLanguageChanged = { language -> viewModel.dispatch(AppIntent.SetLanguage(language)) },
                    queueSize = playbackMaxQueueSize,
                    onQueueSizeChanged = playbackController::setMaxQueueSize,
                    automaticUpdates = automaticUpdateChecks ?: me.misa198.airmedy.update.AppUpdatePreferences.DefaultAutomaticChecks,
                    onAutomaticUpdatesChanged = { enabled ->
                        preferenceScope.launch { appUpdatePreferences.setAutomaticChecks(enabled) }
                    },
                    onCheckForUpdates = appUpdateViewModel::checkNow,
                    librarySettings = librarySettingsUiState,
                    onAddLibraryFolder = {
                        clearLibraryRelinkTarget()
                        libraryFolderPicker.launch(null)
                    },
                    onRemoveLibraryFolder = librarySettingsViewModel::removeFolder,
                    onRelinkLibraryFolder = { folder ->
                        rememberLibraryRelinkTarget(folder)
                        libraryFolderPicker.launch(null)
                    },
                    onSyncLibrary = librarySettingsViewModel::sync,
                    onOptimizeLibrarySearch = librarySettingsViewModel::optimizeSearch,
                    onCancelLibraryWork = librarySettingsViewModel::cancel,
                    onLibrarySettingsChanged = librarySettingsViewModel::saveSettings,
                    preventSleep = preventSleep ?: false,
                    onPreventSleep = { enabled -> preferenceScope.launch { playbackPreferences.setPreventSleep(enabled) } },
                    vinylArtwork = vinylArtwork,
                    onVinylArtwork = { enabled -> preferenceScope.launch { playbackPreferences.setVinylArtwork(enabled) } },
                    livingLyricsBackground = livingLyricsBackground,
                    onLivingLyricsBackground = { enabled -> preferenceScope.launch { playbackPreferences.setLivingLyricsBackground(enabled) } },
                    widget = widgetSettings,
                    onWidgetEnabled = { enabled -> PlayerWidget.setEnabled(applicationContext, enabled) },
                    onWidgetTheme = { theme -> PlayerWidget.setTheme(applicationContext, theme) },
                    libraryAnalysis = analysisSettingsUiState,
                    libraryAnalysisActions = me.misa198.airmedy.ui.screens.LibraryAnalysisActions(
                        onEnabledChanged = analysisSettingsViewModel::setEnabled,
                        onWorkersChanged = analysisSettingsViewModel::chooseWorkers,
                        onWorkersCommitted = analysisSettingsViewModel::saveWorkerChoice,
                        onRetry = analysisSettingsViewModel::retry,
                        onResume = analysisSettingsViewModel::resume,
                        onErrorDismissed = analysisSettingsViewModel::dismissError,
                    ),
                    syncState = syncUiState,
                    onRequestLocalNetworkAccess = ::requestLocalNetworkAccess,
                    onPairingQrScanned = { raw ->
                        if (!hasLocalNetworkAccess() || !syncViewModel.acceptsQr(raw)) false else {
                            syncViewModel.pair(raw)
                            viewModel.dispatch(AppIntent.NavigateBack)
                            true
                        }
                    },
                    onUnpair = syncViewModel::unpair,
                    onSyncScreenVisible = syncViewModel::onSyncScreenVisible,
                    lastFmStatus = lastFmStatus,
                    onLastFmConnect = {
                        lastFm.authorizationUrl()?.let { url -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    },
                    onLastFmDisconnect = { lastFm.requestDisconnect() },
                    lyricsSettings = lyricsSettings,
                    localLyrics = localLyricsSettings,
                    onPreferLocalLyricsChanged = lyricsLibraryViewModel::setPreferLocal,
                    onLyricsSubfolderEnabledChanged = lyricsLibraryViewModel::setSubfolderEnabled,
                    onLyricsSubfolderNameSaved = lyricsLibraryViewModel::saveSubfolderName,
                    onLyricsFolderEnabledChanged = lyricsLibraryViewModel::setFolderEnabled,
                    onChooseLyricsFolder = { lyricsFolderPicker.launch(null) },
                    onClearLyricsFolder = lyricsLibraryViewModel::clearFolder,
                    onDismissLyricsError = lyricsLibraryViewModel::dismissError,
                    artistArtwork = artistArtworkSettings,
                    onArtistArtworkAutomaticFetchChanged = artistArtworkSettingsViewModel::setAutomaticFetch,
                    onArtistArtworkEnabledChanged = artistArtworkSettingsViewModel::setEnabled,
                    onArtistArtworkMove = artistArtworkSettingsViewModel::move,
                    onArtistArtworkRemove = artistArtworkSettingsViewModel::remove,
                    onInstallArtistArtworkPlugin = {
                        artistArtworkPluginPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    },
                    lyricsPluginSettings = pluginSettings,
                    onLyricsPluginAction = lyricsPluginSettingsViewModel::dispatch,
                    onInstallLyricsPlugin = {
                        lyricsPluginPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    },
                    onLyricsGlowChanged = { enabled -> preferenceScope.launch { lyricsPreferences.setGlowEnabled(enabled) } },
                    crossfadeSeconds = crossfadeSettings.seconds,
                    lastEnabledCrossfadeSeconds = crossfadeSettings.lastEnabledSeconds,
                    onCrossfadeSecondsChanged = { preferenceScope.launch { playbackPreferences.setCrossfadeSeconds(it) } },
                    blendArtworkDuringCrossfade = crossfadeSettings.blendArtworkDuringCrossfade,
                    onBlendArtworkDuringCrossfadeChanged = playbackController::setBlendArtworkDuringCrossfade,
                    livingArtworkBackground = livingArtworkBackground,
                    onLivingArtworkBackgroundChanged = { enabled -> preferenceScope.launch { playbackPreferences.setLivingArtworkBackground(enabled) } },
                    livingArtworkStyle = livingArtworkStyle,
                    onLivingArtworkStyleChanged = { style -> preferenceScope.launch { playbackPreferences.setLivingArtworkStyle(style) } },
                    showFullscreenQualityBadge = showFullscreenQualityBadge,
                    onShowFullscreenQualityBadgeChanged = { enabled -> preferenceScope.launch { playbackPreferences.setShowFullscreenQualityBadge(enabled) } },
                    keepScreenOnForLyrics = keepScreenOnForLyrics,
                    onKeepScreenOnForLyricsChanged = { enabled -> preferenceScope.launch { playbackPreferences.setKeepScreenOnForLyrics(enabled) } },
                    normalizationAvailable = normalizationAvailable,
                    normalization = normalizationSettings,
                    onNormalizationChanged = { edit ->
                        preferenceScope.launch {
                            try {
                                normalizationPreferences.update { current -> current.edit() }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                // Desktop rejects enabling without analysis and invalid targets.
                                Log.w("AirmedyNormalization", "Normalization change rejected", error)
                            }
                        }
                    },
                    equalizer = equalizerSettings,
                    onEqualizerEnabledChanged = { enabled -> preferenceScope.launch { equalizerPreferences.setEnabled(enabled) } },
                    onEqualizerPresetSelected = { key -> preferenceScope.launch { equalizerPreferences.selectPreset(key) } },
                    onEqualizerBandChanged = { index, gain -> preferenceScope.launch { equalizerPreferences.setBand(equalizerSettings, index, gain) } },
                    autoAdvanceNotifications = crossfadeSettings.autoAdvanceNotifications,
                    onAutoAdvanceNotifications = { preferenceScope.launch { playbackPreferences.setAutoAdvanceNotifications(it) } },
                    onPreamp = { preferenceScope.launch { equalizerPreferences.setPreamp(it) } },
                    onWidth = { preferenceScope.launch { equalizerPreferences.setWidth(it) } },
                    onRename = { key, name -> preferenceScope.launch { equalizerPreferences.renameProfile(key, name) } },
                    onEqualizerProfileCreate = { name -> preferenceScope.launch { equalizerPreferences.createProfile(name) } },
                    onEqualizerProfileReset = { key -> preferenceScope.launch { equalizerPreferences.resetDefault(key) } },
                    onEqualizerProfileDelete = { key -> preferenceScope.launch { equalizerPreferences.deleteProfile(key) } },
                ),
            )
            val playback = PlaybackModel(
                state = playbackState,
                queue = playbackQueue,
                queueTracks = allTracks,
                maxQueueSize = playbackMaxQueueSize,
                onMaxQueueSizeChange = playbackController::setMaxQueueSize,
                lyrics = lyrics,
                lyricsLoading = lyricsLoading,
                lyricsFailed = lyricsFailed,
                lyricsGlowEnabled = lyricsSettings.glowEnabled,
                canFindLyrics = true,
                onRefreshLyrics = playbackController::refreshLyrics,
                onSearchLyrics = { track, title, artist -> lyricsService.search(track.id, title, artist) },
                onLyricsSelected = { trackId, lyric, export ->
                    selectPlaybackLyricsAndExport(
                        trackId = trackId,
                        lyric = lyric.lyric,
                        save = {
                            lyricsLibraryViewModel.service.save(lyric.lyric, trackId)
                            runCatching { lyricsLibrary.saveProviderLyrics(trackId, lyric.lyric) }
                        },
                        export = if (export) {
                            { lyricsLibraryViewModel.service.export(lyric, trackId) }
                        } else {
                            null
                        },
                    )
                },
                artworkCrossfade = artworkCrossfade,
                blendArtworkDuringCrossfade = crossfadeSettings.blendArtworkDuringCrossfade,
                livingArtworkBackground = livingArtworkBackground,
                livingArtworkStyle = livingArtworkStyle,
                showFullscreenQualityBadge = showFullscreenQualityBadge,
                keepScreenOnForLyrics = keepScreenOnForLyrics,
                systemVolume = systemMusicVolumeState,
                onPrevious = playbackController::previous,
                onPlayPause = {
                    when (playbackState) {
                        is PlaybackState.Playing -> playbackController.pause()
                        is PlaybackState.Paused -> playbackController.resume()
                        else -> Unit
                    }
                },
                onNext = playbackController::next,
                onSeek = playbackController::seekTo,
                onQueueTrackSelected = playbackController::selectQueueTrack,
                onQueueReordered = playbackController::reorderQueue,
                onQueueTrackRemoved = playbackController::removeFromQueue,
                onShuffleChange = playbackController::setShuffle,
                onRepeatModeChange = playbackController::setRepeatMode,
                onFavoriteToggle = { trackId, favorite ->
                    preferenceScope.launch { favoriteUpdates.set(trackId, favorite) }
                },
                onTrackPlayNext = playbackController::playNext,
                onTrackAddToQueue = { trackId -> playbackController.append(listOf(trackId)) },
                onTracksPlayNext = { ids -> playbackController.playNext(ids) },
                onTracksAddToQueue = { ids -> playbackController.append(ids) },
                moodRadioEligibleTrackIds = moodRadioEligibleTrackIds,
                onStartMoodRadio = playbackController::startMoodRadio,
                moodRadioActive = moodRadioActive,
                onSystemVolumeChange = { volume ->
                    if (muted) playbackController.setMuted(false)
                    setSystemMusicVolume(volume.coerceIn(0f, 1f))
                    systemMusicVolumeState = currentSystemMusicVolume()
                },
                onMiniPlayerDismiss = playbackController::clearQueue,
                onOpenMediaOutputSwitcher = ::openMediaOutputSwitcher,
                onEditMetadata = { track ->
                    metadataEditViewModel.load(track.id, track.artworkPath)
                },
                onOpenFile = { track -> openLocalTrack(track, share = false) },
                onShareFile = { track -> openLocalTrack(track, share = true) },
                muted = muted,
                onToggleMute = { playbackController.toggleMute() },
                vinylArtwork = vinylArtwork,
                livingLyricsBackground = livingLyricsBackground,
            )
            App(
                uiState = uiState,
                appUpdate = appUpdate,
                onDismissAppUpdate = appUpdateViewModel::dismiss,
                destinations = destinations,
                playback = playback,
                searchRequest = searchRequests,
                onIntent = viewModel::dispatch,
                playerFoldingFeatures = playerFolds,
                onFullScreenPlayerVisibilityChanged = { visible ->
                    isFullScreenPlayerVisible = visible
                    updateSystemBarAppearance(darkTheme, visible)
                },
                onDismissSyncFailure = AndroidSyncRuntime::idle,
                moodAnalysisEnabled = libraryAnalysisEnabled == true,
                loadMoodGrid = {
                    me.misa198.airmedy.library.storage.LocalAnalysisRepository((application as AirmedyApplication).storage.database).moodDensityGrid()
                },
                recheckMoodAnalysis = {
                    me.misa198.airmedy.library.storage.LocalAnalysisRepository((application as AirmedyApplication).storage.database).analysisEnabled()
                },
            )
            val editingArtist = artistArtworkEditing
            if (artistArtworkEditorVisible && editingArtist != null) {
                ArtistArtworkEditor(
                    artistID = editingArtist.id,
                    artistName = editingArtist.name,
                    currentArtworkPath = editingArtist.artworkPath,
                    state = artistArtworkEditorState,
                    onQueryChanged = artistArtworkEditorViewModel::setQuery,
                    onSearch = artistArtworkEditorViewModel::search,
                    onSelect = artistArtworkEditorViewModel::select,
                    onLoadThumbnail = artistArtworkEditorViewModel::loadThumbnail,
                    onSave = { artistArtworkEditorViewModel.save(editingArtist.id) },
                    onChooseFile = {
                        artistArtworkLocalPickToken = artistArtworkEditorViewModel.beginLocalPick()
                        artistArtworkImagePicker.launch(arrayOf("image/png", "image/jpeg"))
                    },
                    onDismiss = {
                        artistArtworkEditorVisible = false
                        artistArtworkEditing = null
                        artistArtworkEditorViewModel.reset()
                    },
                )
            }
            if (metadataEditState.trackId != null) {
                me.misa198.airmedy.ui.screens.MetadataEditContent(
                    state = metadataEditState,
                    onUpdate = metadataEditViewModel::update,
                    onNumber = metadataEditViewModel::setNumber,
                    onChooseArtwork = {
                        metadataEditViewModel.beginArtworkPick()
                        metadataArtworkPicker.launch(arrayOf("image/png", "image/jpeg"))
                    },
                    onRemoveArtwork = metadataEditViewModel::removeArtwork,
                    onExportArtwork = ::exportMetadataArtwork,
                    onSaveOriginal = { exportMetadataOriginal(metadataEditViewModel.originalFileName()) },
                    onSave = metadataEditViewModel::save,
                    onRetry = { metadataEditState.trackId?.let { id -> metadataEditViewModel.load(id) } },
                    onDismiss = {
                        if (!metadataEditState.saving) {
                            metadataEditViewModel.reset()
                        }
                    },
                )
            }
        }
    }

    private fun openLocalTrack(track: me.misa198.airmedy.sync.LibraryTrack, share: Boolean) {
        val path = track.audioPath ?: return
        lifecycleScope.launch {
            val app = application as AirmedyApplication
            val repository = me.misa198.airmedy.library.storage.LocalLibraryRepository(app.storage.database)
            val folder = repository.folderForPath(path)
            val uri = folder?.let { app.libraryFiles.fileUri(it, path) }
            if (uri == null) {
                android.widget.Toast.makeText(this@MainActivity, R.string.metadata_open_failed, android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            val extension = (track.audioPath ?: path).substringAfterLast('.', "")
            val mime = android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(extension) ?: "audio/*"
            try {
                if (share) {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = mime
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(send, getString(R.string.track_info_share_file)))
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    })
                }
            } catch (_: Exception) {
                android.widget.Toast.makeText(this@MainActivity, R.string.metadata_open_failed, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun exportMetadataArtwork() {
        val data = metadataEditViewModel.beginArtworkExport() ?: return
        val mime = runCatching { me.misa198.airmedy.library.metadata.MetadataArtworkValidator.mime(data) }
            .getOrDefault("image/jpeg")
        val extension = if (mime == "image/png") "png" else "jpg"
        metadataArtworkExporter.launch(
            Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType(mime)
                .putExtra(Intent.EXTRA_TITLE, "Artwork.$extension"),
        )
    }

    private fun exportMetadataOriginal(name: String) {
        if (!metadataEditViewModel.beginOriginalExport()) return
        metadataOriginalExporter.launch(originalDocumentIntent(name))
    }

    @androidx.compose.runtime.Composable
    private fun MetadataRecoveryPrompt() {
        val problems by (application as AirmedyApplication).metadataEditTransaction.recoveryProblems
            .collectAsStateWithLifecycle()
        val exportFailed by metadataEditViewModel.recoveryExportFailed.collectAsStateWithLifecycle()
        var dismissed by androidx.compose.runtime.saveable.rememberSaveable {
            androidx.compose.runtime.mutableStateOf(listOf<String>())
        }
        val paths = problems.mapNotNull { it.path }.distinct().filterNot { it in dismissed }
        if (paths.isEmpty()) return
        AirmedyTheme(themeMode = ThemeMode.System) {
            me.misa198.airmedy.ui.screens.MetadataRecoveryDialog(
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

    private fun originalDocumentIntent(name: String) = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .setType("audio/*")
        .putExtra(Intent.EXTRA_TITLE, name)

    /** Holds only the application resolver, so an export can finish after this Activity is gone. */
    private fun exportDocument(uri: android.net.Uri): me.misa198.airmedy.library.metadata.ExportTarget {
        val resolver = applicationContext.contentResolver
        return object : me.misa198.airmedy.library.metadata.ExportTarget {
            override fun output() = resolver.openOutputStream(uri, "wt") ?: error("No output stream")
            override fun input() = resolver.openInputStream(uri) ?: error("No input stream")
            override fun delete() {
                android.provider.DocumentsContract.deleteDocument(resolver, uri)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateRequestedOrientation(newConfig)
    }

    private fun updateRequestedOrientation(configuration: Configuration) {
        val orientation = appRequestedOrientation(configuration.smallestScreenWidthDp)
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        addPendingLink(pendingLinks, intent)
        deliverStartedWork()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelableArrayList(PendingLinksKey, ArrayList(pendingLinks))
        outState.putString(RelinkFolderIDKey, libraryRelinkFolder?.id)
        outState.putString(RelinkFolderPathKey, libraryRelinkFolder?.path)
        super.onSaveInstanceState(outState)
    }

    internal fun rememberLibraryRelinkTarget(folder: WatchedFolder) {
        libraryRelinkFolder = folder
    }

    internal fun pendingLibraryRelinkTarget(): WatchedFolder? = libraryRelinkFolder

    /** The folder picker consumes the target once, whether it was relink or add. */
    internal fun takeLibraryRelinkTarget(): WatchedFolder? {
        val target = libraryRelinkFolder
        libraryRelinkFolder = null
        return target
    }

    internal fun clearLibraryRelinkTarget() {
        libraryRelinkFolder = null
    }

    /**
     * The one picker-result path. The ViewModel persists the target and URI
     * before trying, so it is safe to consume the Activity-only target here.
     */
    internal fun handleLibraryFolderPicked(uri: Uri) {
        val relink = libraryRelinkFolder
        if (relink != null) {
            // restoreAccess persists the pick before it returns, so the
            // Activity-only target is consumed only after that copy exists.
            librarySettingsViewModel.restoreAccess(relink, uri.toString())
            libraryRelinkFolder = null
        } else {
            librarySettingsViewModel.addFolder(uri.toString())
        }
    }

    internal fun librarySettingsViewModelForTest(): LibrarySettingsViewModel = librarySettingsViewModel

    private fun Bundle?.restoredLibraryRelinkTarget(): WatchedFolder? {
        val id = this?.getString(RelinkFolderIDKey) ?: return null
        val path = getString(RelinkFolderPathKey) ?: return null
        return WatchedFolder(id, path)
    }

    private fun addPendingLink(target: MutableList<Intent>, intent: Intent?) {
        if (intent?.data == null) return
        target += intent
    }

    /**
     * The single drain path for started work. Links are owned by the Activity
     * and saved in its instance state, so rotation and process recreation keep
     * them; nothing is delivered while the Activity is stopped. A link is
     * removed before handling, and every open is a separate delivery.
     */
    private fun deliverStartedWork() {
        if (!activityStarted || !bootstrapReady()) return
        if (playbackRestartPending) {
            // Stays pending if Android refuses, so the next start tries again.
            runCatching { startService(Intent(this, PlaybackService::class.java)) }
                .onSuccess { playbackRestartPending = false }
        }
        while (pendingLinks.isNotEmpty()) {
            val link = pendingLinks.removeAt(0)
            handleLastFmIntent(link)
            handlePairingIntent(link)
        }
    }

    /** A pairing link copied from Airmedy Desktop is an alternative to scanning its QR code. */
    private fun handlePairingIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "airmedy" || uri.host != "pair") return
        intent.data = null
        viewModel.dispatch(AppIntent.ShowPageFromRoot(AppStackPage.SettingsSync))
        syncViewModel.openPairingLink(uri.toString())
    }

    private fun handleLastFmIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (isLastFmAuthRoute(uri.scheme, uri.host, uri.path)) {
            intent.data = null
            lastFm.completeAuthorization(uri)
        }
    }

    private fun updateSystemBarAppearance(darkTheme: Boolean, fullScreenPlayerVisible: Boolean) {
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

    private companion object {
        const val NotificationPermissionRequest = 51
        const val PendingLinksKey = "pending_links"
        const val RelinkFolderIDKey = "relink_folder_id"
        const val RelinkFolderPathKey = "relink_folder_path"
    }

    private fun currentSystemMusicVolume(): Float {
        val manager = getSystemService(AudioManager::class.java)
        return normalizeSystemMusicVolume(
            current = manager.getStreamVolume(AudioManager.STREAM_MUSIC),
            maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
        )
    }

    private fun setSystemMusicVolume(volume: Float) {
        val manager = getSystemService(AudioManager::class.java)
        val maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        manager.setStreamVolume(AudioManager.STREAM_MUSIC, (maximum * volume).roundToInt(), 0)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> predictSystemMusicVolumeChange(-1)
            KeyEvent.KEYCODE_VOLUME_UP -> predictSystemMusicVolumeChange(1)
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun predictSystemMusicVolumeChange(direction: Int) {
        val manager = getSystemService(AudioManager::class.java)
        val maximum = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        systemMusicVolumeState = adjustSystemMusicVolume(systemMusicVolumeState, maximum, direction)
    }

    private fun openMediaOutputSwitcher() {
        if (canShowSystemMediaOutputSwitcher(Build.VERSION.SDK_INT)) {
            showSystemOutputSwitcher(
                router = MediaRouter2.getInstance(this),
                sessionToken = AndroidPlaybackSession.tokenOrNull(),
            )
        }
    }

    private fun isDarkTheme(themeMode: ThemeMode): Boolean = when (themeMode) {
        ThemeMode.System -> {
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        ThemeMode.Light -> false
        ThemeMode.Dark, ThemeMode.Oled -> true
    }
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

@Preview
@Composable
fun AppAndroidPreview() {
    App()
}

internal fun appRequestedOrientation(smallestScreenWidthDp: Int): Int =
    if (smallestScreenWidthDp >= 600) ActivityInfo.SCREEN_ORIENTATION_USER
    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
