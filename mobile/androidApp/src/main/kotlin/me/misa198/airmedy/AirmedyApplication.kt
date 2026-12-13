package me.misa198.airmedy

import android.app.Application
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

internal open class AirmedyApplication : Application(), LibraryRuntimeHost {
    internal val lyricsPlugins by lazy { createLyricsPluginService(this) }
    internal val artistArtworkPlugins by lazy {
        me.misa198.airmedy.artistartwork.createArtistArtworkPluginService(this)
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

    override fun onCreate() {
        super.onCreate()
        // Both runtimes wrap the app-scoped database object. They do no I/O and
        // are available before the first query opens the file on a worker.
        AndroidSyncRuntime.initialize(this)
        AndroidPlaybackRuntime.initialize(this, this)
        AndroidPlaylistRuntime.initialize(this, this)
        bootstrap.start()
    }
}
