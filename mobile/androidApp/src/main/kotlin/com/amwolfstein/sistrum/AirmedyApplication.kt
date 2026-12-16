package com.amwolfstein.sistrum

import android.app.Application
import kotlinx.coroutines.launch
import com.amwolfstein.sistrum.lastfm.AndroidLastFmRuntime
import com.amwolfstein.sistrum.library.listening.ListeningRuntime
import com.amwolfstein.sistrum.musicbrainz.LocalMusicBrainzCache
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzHttpClient
import com.amwolfstein.sistrum.musicbrainz.MusicBrainzService
import com.amwolfstein.sistrum.library.scan.AndroidLibraryRuntime
import com.amwolfstein.sistrum.library.scan.LibraryRuntimeHost
import com.amwolfstein.sistrum.library.playlists.AndroidPlaylistRuntime
import com.amwolfstein.sistrum.library.storage.AirmedyStorage
import com.amwolfstein.sistrum.library.storage.LibraryBootstrap
import com.amwolfstein.sistrum.lyrics.createLyricsPluginService
import com.amwolfstein.sistrum.player.AndroidPlaybackRuntime
import com.amwolfstein.sistrum.player.PlaybackLibraryEvents

internal open class AirmedyApplication : Application(), LibraryRuntimeHost,
    com.amwolfstein.sistrum.library.metadata.MetadataRecoveryGate {
    open override fun needsRecovery(path: String): Boolean = metadataEditTransaction.needsRecovery(path)

    open override suspend fun awaitRecovery(path: String) = metadataEditTransaction.awaitRecovery(path)

    internal val lyricsPlugins by lazy { createLyricsPluginService(this) }
    internal val artistArtworkPlugins by lazy {
        com.amwolfstein.sistrum.artistartwork.createArtistArtworkPluginService(this)
    }

    internal val libraryFiles by lazy { com.amwolfstein.sistrum.library.scan.SafFolderFiles(this) }

    /** One metadata edit path shared by the track-info editor, playback and startup recovery. */
    internal val metadataEditTransaction by lazy {
        com.amwolfstein.sistrum.library.metadata.MetadataEditTransaction(
            libraryFiles,
            java.io.File(filesDir, "metadata-edits"),
        )
    }

    internal val metadataEdits by lazy {
        val repository = com.amwolfstein.sistrum.library.storage.LocalLibraryRepository(storage.database)
        val files = libraryFiles
        com.amwolfstein.sistrum.library.metadata.MetadataEditService(
            repository = repository,
            files = files,
            artwork = libraryRuntime.artworkCache,
            writer = com.amwolfstein.sistrum.library.metadata.TagLibMetadataWriter(files, metadataEditTransaction),
            playback = object : com.amwolfstein.sistrum.library.metadata.MetadataPlayback {
                override suspend fun prepareMetadataEdit(trackId: String): Any =
                    com.amwolfstein.sistrum.player.PlaybackService.metadataPlayback()
                        ?.prepareMetadataEdit(trackId) ?: Unit

                override suspend fun finishMetadataEdit(trackId: String, session: Any) {
                    com.amwolfstein.sistrum.player.PlaybackService.metadataPlayback()
                        ?.finishMetadataEdit(trackId, session)
                }

                override suspend fun refreshMetadataEdit(trackId: String) {
                    com.amwolfstein.sistrum.player.PlaybackService.metadataPlayback()
                        ?.refreshMetadataEdit(trackId)
                }
            },
            onChanged = { libraryRuntime.notifyMetadataChanged() },
        )
    }

    /** The one app-scoped database and the graph rooted at it. */
    internal val storage by lazy {
        AirmedyStorage(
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
                lastFm.favoriteChanged(change.trackID, change.isFavorite)
            },
        )
    }

    internal open val bootstrap: LibraryBootstrap by lazy {
        LibraryBootstrap(storage, onReady = { graph ->
            libraryRuntime.attach(graph)
            listening.start()
        })
    }

    /** Listening history, playback tracker and analytics share one writer. */
    internal val listening by lazy {
        ListeningRuntime(this, storage.database)
    }

    /** One app-scoped Last.fm service, used by the UI and playback alike. */
    internal val lastFm by lazy { AndroidLastFmRuntime.initialize(this) }

    /** One app-scoped MusicBrainz service and response cache. */
    internal val musicBrainz by lazy {
        MusicBrainzService(LocalMusicBrainzCache(storage.database), MusicBrainzHttpClient())
    }

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(com.amwolfstein.sistrum.settings.AppLocale.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        // Resolve the private directory and start the writer on a worker. No
        // storage check or directory creation belongs on the main thread.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            com.amwolfstein.sistrum.logging.AirmedyLog.install(
                com.amwolfstein.sistrum.logging.RotatingLogFile(java.io.File(filesDir, "logs")),
            )
            com.amwolfstein.sistrum.logging.AirmedyLog.i("app", "app_launch")
            // A failed write leaves the flag unset, so the next launch retries.
            runCatching { com.amwolfstein.sistrum.settings.ThemePreferences(this@AirmedyApplication).initializePlatformLocale() }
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
