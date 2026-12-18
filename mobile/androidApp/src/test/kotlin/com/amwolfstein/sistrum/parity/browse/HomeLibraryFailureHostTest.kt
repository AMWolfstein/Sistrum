package com.amwolfstein.sistrum.parity.browse

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.App
import com.amwolfstein.sistrum.AppDestinationModels
import com.amwolfstein.sistrum.HomeDestinationModel
import com.amwolfstein.sistrum.MainViewModel
import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.scan.LibrarySnapshot
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.settings.AppLanguage
import com.amwolfstein.sistrum.settings.SettingsDefaults
import com.amwolfstein.sistrum.settings.ThemeMode
import com.amwolfstein.sistrum.settings.ThemeModeStore
import com.amwolfstein.sistrum.ui.screens.LibraryDisplayPreferences
import com.amwolfstein.sistrum.ui.screens.LibraryTracksViewModel
import com.amwolfstein.sistrum.ui.screens.LocalDetailSnapshots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Home over the real local database, snapshots and view model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE, qualifiers = "w900dp-h1600dp")
class HomeLibraryFailureHostTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication() as Application
    private lateinit var root: File
    private lateinit var storage: SistrumStorage
    private lateinit var library: LocalLibraryRepository
    private lateinit var tracks: LibraryTracksViewModel
    private lateinit var viewModel: MainViewModel
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val themeStore =
        object : ThemeModeStore {
            override val themeMode: Flow<ThemeMode> = flowOf(ThemeMode.Dark)
            override val reduceTransparency: Flow<Boolean> = flowOf(true)
            override val accentColor: Flow<String> = flowOf(SettingsDefaults.AccentHex)
            override val language: Flow<AppLanguage> = flowOf(SettingsDefaults.Language)

            override suspend fun setThemeMode(themeMode: ThemeMode) = Unit

            override suspend fun setReduceTransparency(enabled: Boolean) = Unit

            override suspend fun setAccentColor(hex: String) = Unit

            override suspend fun setLanguage(language: AppLanguage) = Unit
        }

    @Before
    fun setUp() {
        root = File(System.getProperty("java.io.tmpdir"), "sistrum-home-failure-${System.nanoTime()}").apply { mkdirs() }
        storage = SistrumStorage(app, root, false, Dispatchers.IO)
        runBlocking { storage.start() }
        library = LocalLibraryRepository(storage.database)
        val snapshots =
            LocalDetailSnapshots(
                library,
                DiskArtworkCache(File(root, "artwork"), Dispatchers.IO),
                MutableStateFlow(LibrarySnapshot()),
            )
        val store = PreferenceDataStoreFactory.create(scope = storeScope) { File(root, "display.preferences_pb") }
        tracks =
            LibraryTracksViewModel(
                snapshots,
                PlaybackController(app) { null },
                LibraryDisplayPreferences(store),
            )
        viewModel = MainViewModel(themeStore)
    }

    @After
    fun tearDown() {
        tracks.viewModelScope.cancel()
        viewModel.viewModelScope.cancel()
        storeScope.cancel()
        storage.close()
        root.deleteRecursively()
    }

    @Test
    fun U_HOME_01_failed_library_read_shows_error_not_empty_card_and_retry_recovers() {
        val trackId = runBlocking { add("Song One") }
        val db = storage.database.openHelper.writableDatabase
        db.execSQL(
            "UPDATE tracks SET play_count=1, updated_at='2026-05-01T00:00:00Z' WHERE id=?",
            arrayOf<Any?>(trackId),
        )
        // The first library read fails for real: the tracks table is unavailable.
        db.execSQL("ALTER TABLE tracks RENAME TO tracks_unavailable")
        val error = app.getString(R.string.storage_recovery)
        val retry = app.getString(R.string.insight_retry)
        val emptyTitle = app.getString(R.string.library_empty_title)
        compose.setContent {
            val home by tracks.homeUiState.collectAsState()
            val state by viewModel.uiState.collectAsState()
            App(
                uiState = state,
                destinations =
                    AppDestinationModels(
                        home = HomeDestinationModel(state = home, onRetry = tracks::retry),
                    ),
                onIntent = viewModel::dispatch,
            )
        }

        compose.waitUntil(10_000) { compose.onAllNodesWithText(error).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(error).assertExists()
        compose.onNodeWithText(retry).assertExists()
        assertTrue(
            "a failed read must not show the empty-library card",
            compose.onAllNodesWithText(emptyTitle).fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(tracks.homeUiState.value.failed)

        // The storage issue is fixed; Retry reads the library again and Home shows its content.
        db.execSQL("ALTER TABLE tracks_unavailable RENAME TO tracks")
        compose.onNodeWithText(retry).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Song One").fetchSemanticsNodes().isNotEmpty() }
        assertFalse(tracks.homeUiState.value.failed)
        assertEquals(0, compose.onAllNodesWithText(error).fetchSemanticsNodes().size)
        assertEquals(
            listOf(trackId),
            tracks.homeUiState.value.keepListeningTracks
                .map { it.id },
        )
    }

    private suspend fun add(title: String): String {
        val value =
            LibraryPolicy.build(
                MetadataRead(
                    track = Track(path = "/Music/$title.flac", title = title, rawArtistNames = "Artist", mtime = 1),
                    album = Album(title = "Album"),
                ),
                LibrarySettings(),
                Md5LibraryIdentity::id,
            )
        library.persist(value)
        return value.track.id
    }
}
