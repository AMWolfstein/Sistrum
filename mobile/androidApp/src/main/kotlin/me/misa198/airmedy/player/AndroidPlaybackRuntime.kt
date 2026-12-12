package me.misa198.airmedy.player

import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.coroutines.flow.first
import me.misa198.airmedy.AirmedyApplication
import me.misa198.airmedy.BuildConfig
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.storage.LocalLibraryRepository
import me.misa198.airmedy.library.storage.StoragePaths
import me.misa198.airmedy.sync.AndroidSyncRuntime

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
        // The library browsers still send sync-mirror IDs until T020; resolve
        // those before the player rejects a track the screen still offers.
        initialize(
            appContext,
            PlaybackLibraryWithFallback(
                primary = local,
                fallback = SyncMirrorPlaybackLibrary(
                    filesDir = appContext.filesDir,
                    tracks = { AndroidSyncRuntime.syncStore().tracks.first() },
                    analysis = { trackId -> AndroidSyncRuntime.syncStore().analysis(trackId) },
                ),
            ),
        )
    }

    /** Test and host entry point with an explicit library adapter. */
    fun initialize(context: Context, library: PlaybackLibrary) {
        val appContext = context.applicationContext
        if (this.appContext === appContext && this.library === library) return
        this.appContext = appContext
        this.library = library
        resolver = PlaybackItemResolver { trackId ->
            val item = library.item(trackId)
            if (item == null) Log.w(PlaybackLogTag, "Resolve failed: track is not in the local library id=$trackId")
            else Log.d(PlaybackLogTag, "Resolved id=$trackId path=${item.audioPath} uri=${item.audioUri}")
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
