package com.amwolfstein.sistrum.library.playlists

import android.content.Context
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository

/**
 * App-scoped local playlist authority. The same service is shared by the
 * browser, details and import/export screens; it never talks to the desktop.
 */
internal object AndroidPlaylistRuntime {
    private var appContext: Context? = null
    private var service: PlaylistService? = null
    private var repository: LocalPlaylistRepository? = null
    private var library: LocalLibraryRepository? = null
    private var artwork: DiskArtworkCache? = null

    fun initialize(
        context: Context,
        application: com.amwolfstein.sistrum.SistrumApplication,
    ) {
        val appContext = context.applicationContext
        if (this.appContext === appContext && service != null) return
        // Share the scanner's cache instance so cleanup sees this service's
        // registrations. A second instance over the same directory cannot.
        val cache = application.libraryRuntime.artworkCache
        val localLibrary = application.libraryRepository
        val repository =
            LocalPlaylistRepository(
                application.storage.database,
                localLibrary,
                search = localLibrary.searchIndex,
            )
        this.appContext = appContext
        this.library = localLibrary
        this.repository = repository
        this.artwork = cache
        this.service =
            PlaylistService(
                repository = repository,
                files = AndroidPlaylistFiles(appContext.contentResolver),
                artwork = PlaylistArtworkStore { data -> cache.publishCover(data) },
            )
    }

    fun service(): PlaylistService = checkNotNull(service) { "AndroidPlaylistRuntime is not initialized" }

    fun repository(): LocalPlaylistRepository = checkNotNull(repository) { "AndroidPlaylistRuntime is not initialized" }

    fun library(): LocalLibraryRepository = checkNotNull(library) { "AndroidPlaylistRuntime is not initialized" }

    fun artwork(): DiskArtworkCache = checkNotNull(artwork) { "AndroidPlaylistRuntime is not initialized" }
}
