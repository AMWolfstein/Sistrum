package com.amwolfstein.sistrum.player

import android.content.Context
import com.amwolfstein.sistrum.logging.AirmedyLog as Log
import java.io.File
import com.amwolfstein.sistrum.AirmedyApplication
import com.amwolfstein.sistrum.BuildConfig
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.StoragePaths

/** Application-scoped composition root for Android playback. */
internal object AndroidPlaybackRuntime {
    private var appContext: Context? = null
    private var library: PlaybackLibrary? = null
    private var resolver: PlaybackItemResolver? = null

    fun initialize(context: Context, application: AirmedyApplication) {
        val appContext = context.applicationContext
        if (this.appContext === appContext && library != null) return
        val dataDirectory = StoragePaths
            .databaseFile(appContext.filesDir, BuildConfig.FLAVOR == "dev")
            .parentFile
            ?: appContext.filesDir
        val artwork = DiskArtworkCache(File(dataDirectory, "artwork"))
        val local = LocalPlaybackLibrary(
            context = appContext,
            repository = LocalLibraryRepository(application.storage.database),
            artwork = artwork,
        )
        initialize(appContext, local)
    }

    /** Test and host entry point with an explicit library adapter. */
    fun initialize(context: Context, library: PlaybackLibrary) {
        val appContext = context.applicationContext
        if (this.appContext === appContext && this.library === library) return
        this.appContext = appContext
        this.library = library
        resolver = PlaybackItemResolver { trackId ->
            val item = library.item(trackId)
            if (item == null) Log.w(PlaybackLogTag, "playback_resolve_failed")
            else Log.d(PlaybackLogTag, "playback_resolved")
            item
        }
    }

    fun requireLibrary(): PlaybackLibrary = checkNotNull(library) {
        "AndroidPlaybackRuntime is not initialized"
    }

    /** Validates a restored queue against the authoritative local tracks. */
    suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> =
        requireLibrary().availableTrackIds(trackIds)

    fun controller(): PlaybackController {
        val context = checkNotNull(appContext) { "AndroidPlaybackRuntime is not initialized" }
        val resolver = checkNotNull(resolver) { "AndroidPlaybackRuntime is not initialized" }
        return PlaybackController(context, resolver)
    }
}

/** Resolves an absolute local path or a legacy app-private relative asset. */
internal fun resolvePlaybackFile(filesDir: File, storedPath: String?): File? = storedPath?.let { path ->
    File(path).let { candidate -> if (candidate.isAbsolute) candidate else File(filesDir, path) }
}
