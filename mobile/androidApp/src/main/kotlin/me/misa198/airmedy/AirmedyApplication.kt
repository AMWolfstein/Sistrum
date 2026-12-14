package me.misa198.airmedy

import android.app.Application
import kotlinx.coroutines.launch
import me.misa198.airmedy.lastfm.AndroidLastFmRuntime
import me.misa198.airmedy.library.listening.ListeningRuntime
import me.misa198.airmedy.musicbrainz.LocalMusicBrainzCache
import me.misa198.airmedy.musicbrainz.MusicBrainzHttpClient
import me.misa198.airmedy.musicbrainz.MusicBrainzService
import me.misa198.airmedy.library.scan.AndroidLibraryRuntime
import me.misa198.airmedy.library.scan.LibraryRuntimeHost
import me.misa198.airmedy.library.playlists.AndroidPlaylistRuntime
import me.misa198.airmedy.library.storage.AirmedyStorage
import me.misa198.airmedy.library.storage.LibraryBootstrap
import me.misa198.airmedy.lyrics.createLyricsPluginService
import me.misa198.airmedy.player.AndroidPlaybackRuntime
import me.misa198.airmedy.player.PlaybackLibraryEvents
import me.misa198.airmedy.sync.AndroidSyncRuntime

internal open class AirmedyApplication : Application(), LibraryRuntimeHost,
    me.misa198.airmedy.library.metadata.MetadataRecoveryGate {
    open override fun needsRecovery(path: String): Boolean = metadataEditTransaction.needsRecovery(path)

    open override suspend fun awaitRecovery(path: String) = metadataEditTransaction.awaitRecovery(path)

    internal val lyricsPlugins by lazy { createLyricsPluginService(this) }
    internal val artistArtworkPlugins by lazy {
        me.misa198.airmedy.artistartwork.createArtistArtworkPluginService(this)
    }

    internal val libraryFiles by lazy { me.misa198.airmedy.library.scan.SafFolderFiles(this) }

    /** One metadata edit path shared by the track-info editor, playback and startup recovery. */
    internal val metadataEditTransaction by lazy {
        me.misa198.airmedy.library.metadata.MetadataEditTransaction(
            libraryFiles,
            java.io.File(filesDir, "metadata-edits"),
        )
    }

    internal val metadataEdits by lazy {
        val repository = me.misa198.airmedy.library.storage.LocalLibraryRepository(storage.database)
        val files = libraryFiles
        me.misa198.airmedy.library.metadata.MetadataEditService(
            repository = repository,
            files = files,
            artwork = libraryRuntime.artworkCache,
            writer = me.misa198.airmedy.library.metadata.TagLibMetadataWriter(files, metadataEditTransaction),
            playback = object : me.misa198.airmedy.library.metadata.MetadataPlayback {
                override suspend fun prepareMetadataEdit(trackId: String): Any =
                    me.misa198.airmedy.player.PlaybackService.metadataPlayback()
                        ?.prepareMetadataEdit(trackId) ?: Unit

                override suspend fun finishMetadataEdit(trackId: String, session: Any) {
                    me.misa198.airmedy.player.PlaybackService.metadataPlayback()
                        ?.finishMetadataEdit(trackId, session)
                }

                override suspend fun refreshMetadataEdit(trackId: String) {
                    me.misa198.airmedy.player.PlaybackService.metadataPlayback()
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
        super.attachBaseContext(me.misa198.airmedy.settings.AppLocale.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        // Resolve the private directory and start the writer on a worker. No
        // storage check or directory creation belongs on the main thread.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            me.misa198.airmedy.logging.AirmedyLog.install(
                me.misa198.airmedy.logging.RotatingLogFile(java.io.File(filesDir, "logs")),
            )
            me.misa198.airmedy.logging.AirmedyLog.i("app", "app_launch")
            // A failed write leaves the flag unset, so the next launch retries.
            runCatching { me.misa198.airmedy.settings.ThemePreferences(this@AirmedyApplication).initializePlatformLocale() }
        }
        // Both runtimes wrap the app-scoped database object. They do no I/O and
        // are available before the first query opens the file on a worker.
        AndroidSyncRuntime.initialize(this)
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
