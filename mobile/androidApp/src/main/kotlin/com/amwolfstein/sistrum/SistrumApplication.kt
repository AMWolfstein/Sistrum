package com.amwolfstein.sistrum

import android.app.Application
import com.amwolfstein.sistrum.library.listening.ListeningRuntime
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import com.amwolfstein.sistrum.library.scan.AndroidLibraryRuntime
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import com.amwolfstein.sistrum.library.storage.LibraryBootstrap
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.lyrics.createLyricsPluginService
import com.amwolfstein.sistrum.musicbrainz.LocalMusicBrainzCache
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzHttpClient
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzService
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.PlaybackLibraryEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal open class SistrumApplication :
    Application(),
    LibraryRuntimeHost,
    com.amwolfstein.sistrum.library.metadata.MetadataRecoveryGate {
    open override fun needsRecovery(path: String): Boolean = metadataEditTransaction.needsRecovery(path)

    open override suspend fun awaitRecovery(path: String) = metadataEditTransaction.awaitRecovery(path)

    internal val lyricsPlugins by lazy { createLyricsPluginService(this) }
    internal val artistArtworkPlugins by lazy {
        com.amwolfstein.sistrum.artistartwork
            .createArtistArtworkPluginService(this)
    }

    /** Application-owned cleanup and session persistence for playback teardown. */
    internal val playbackCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var playbackCleanupJob: Job? = null
    internal val playbackDependencies =
        com.amwolfstein.sistrum.player
            .PlaybackServiceDependencies()

    @Volatile internal var activeMetadataPlayback: com.amwolfstein.sistrum.library.metadata.MetadataPlayback? = null

    internal fun launchPlaybackCleanup(block: suspend () -> Unit): Job {
        val job = playbackCleanupScope.launch { block() }
        playbackCleanupJob = job
        return job
    }

    internal suspend fun awaitPlaybackCleanup() {
        playbackCleanupJob?.join()
    }

    internal val libraryFiles by lazy {
        com.amwolfstein.sistrum.library.scan
            .SafFolderFiles(this)
    }

    /** One metadata edit path shared by the track-info editor, playback and startup recovery. */
    internal val metadataEditTransaction by lazy {
        com.amwolfstein.sistrum.library.metadata.MetadataEditTransaction(
            libraryFiles,
            java.io.File(filesDir, "metadata-edits"),
        )
    }

    /** The one app-scoped library repository, shared by every feature graph. */
    override val libraryRepository by lazy {
        com.amwolfstein.sistrum.library.storage
            .LocalLibraryRepository(storage.database)
    }

    internal val metadataEdits by lazy {
        com.amwolfstein.sistrum.library.metadata.MetadataEditService(
            repository = libraryRepository,
            files = libraryFiles,
            artwork = libraryRuntime.artworkCache,
            writer =
                com.amwolfstein.sistrum.library.metadata
                    .TagLibMetadataWriter(libraryFiles, metadataEditTransaction),
            playback =
                object : com.amwolfstein.sistrum.library.metadata.MetadataPlayback {
                    override suspend fun prepareMetadataEdit(trackId: String): Any =
                        activeMetadataPlayback?.prepareMetadataEdit(trackId) ?: Unit

                    override suspend fun finishMetadataEdit(
                        trackId: String,
                        session: Any,
                    ) {
                        activeMetadataPlayback?.finishMetadataEdit(trackId, session)
                    }

                    override suspend fun refreshMetadataEdit(trackId: String) {
                        activeMetadataPlayback?.refreshMetadataEdit(trackId)
                    }
                },
            onChanged = { libraryRuntime.notifyMetadataChanged() },
            registry = libraryRuntime.metadataEditRegistry,
        )
    }

    /** The one app-scoped database and the graph rooted at it. */
    internal val storage by lazy {
        SistrumStorage(
            context = this,
            filesDir = filesDir,
            development = BuildConfig.FLAVOR == "dev",
        )
    }

    /** Local folder scan service, created once the database is Ready. */
    override val libraryRuntime: AndroidLibraryRuntime by lazy {
        AndroidLibraryRuntime(
            this,
            onTracksDeleted = { ids -> PlaybackLibraryEvents.tracksDeleted(ids) },
            onFavoriteChanged = { change ->
                PlaybackLibraryEvents.favoriteChanged(change.trackID, change.isFavorite)
            },
        )
    }

    internal open val bootstrap: LibraryBootstrap by lazy {
        LibraryBootstrap(storage, repository = libraryRepository, onReady = { graph ->
            libraryRuntime.attach(graph)
            listening.start()
        })
    }

    /** Listening history, playback tracker and analytics share one writer. */
    internal val listening by lazy {
        ListeningRuntime(this, storage.database, libraryRepository = libraryRepository)
    }

    /** One app-scoped MusicBrainz service and response cache. */
    internal val musicBrainz by lazy {
        MusicBrainzService(LocalMusicBrainzCache(storage.database), MusicBrainzHttpClient())
    }

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(
            com.amwolfstein.sistrum.settings.AppLocale
                .wrap(base),
        )
    }

    override fun onCreate() {
        super.onCreate()
        // Resolve the private directory and start the writer on a worker. No
        // storage check or directory creation belongs on the main thread.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            // A 1.0.0 install may have left Last.fm session files or a Keystore key.
            com.amwolfstein.sistrum.settings.LegacyLastFmCleanup
                .clear(filesDir)
            com.amwolfstein.sistrum.logging.SistrumLog.install(
                com.amwolfstein.sistrum.logging
                    .RotatingLogFile(java.io.File(filesDir, "logs")),
            )
            com.amwolfstein.sistrum.logging.SistrumLog
                .i("app", "app_launch")
            // A failed write leaves the flag unset, so the next launch retries.
            runCatching {
                com.amwolfstein.sistrum.settings
                    .ThemePreferences(this@SistrumApplication)
                    .initializePlatformLocale()
            }
        }
        // Both runtimes wrap the app-scoped database object. They do no I/O and
        // are available before the first query opens the file on a worker.
        AndroidPlaybackRuntime.initialize(this, this)
        AndroidPlaylistRuntime.initialize(this, this)
        bootstrap.start()
        // A process death during a metadata replace must restore the durable backup. The same
        // transaction instance serializes this recovery with the editor and blocks only a
        // document whose bytes cannot be proven to be our own torn write.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            metadataEditTransaction.recover()
        }
    }
}
