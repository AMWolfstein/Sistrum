package com.amwolfstein.sistrum.player

import android.content.Context
import com.amwolfstein.sistrum.BuildConfig
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.StoragePaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/** Application-scoped composition root for Android playback. */
internal object AndroidPlaybackRuntime {
    /** One application-owned scope for serialized preference writes. */
    internal val preferenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appContext: Context? = null
    private var library: PlaybackLibrary? = null
    private var resolver: PlaybackItemResolver? = null
    private var preferenceWriter: PlaybackPreferenceWriter? = null
    private var preferenceWriterContext: Context? = null

    fun initialize(
        context: Context,
        application: SistrumApplication,
    ) {
        val appContext = context.applicationContext
        if (this.appContext === appContext && library != null) return
        val dataDirectory =
            StoragePaths
                .databaseFile(appContext.filesDir, BuildConfig.FLAVOR == "dev")
                .parentFile
                ?: appContext.filesDir
        val artwork = DiskArtworkCache(File(dataDirectory, "artwork"))
        val local =
            LocalPlaybackLibrary(
                context = appContext,
                repository = application.libraryRepository,
                artwork = artwork,
            )
        initialize(appContext, local)
    }

    /** Test and host entry point with an explicit library adapter. */
    fun initialize(
        context: Context,
        library: PlaybackLibrary,
    ) {
        val appContext = context.applicationContext
        if (this.appContext === appContext && this.library === library) return
        this.appContext = appContext
        this.library = library
        resolver =
            PlaybackItemResolver { trackId ->
                val item = library.item(trackId)
                if (item == null) {
                    Log.w(PlaybackLogTag, "playback_resolve_failed")
                } else {
                    Log.d(PlaybackLogTag, "playback_resolved")
                }
                item
            }
    }

    fun requireLibrary(): PlaybackLibrary =
        checkNotNull(library) {
            "AndroidPlaybackRuntime is not initialized"
        }

    /** Validates a restored queue against the authoritative local tracks. */
    suspend fun availableTrackIds(trackIds: Collection<String>): Set<String> = requireLibrary().availableTrackIds(trackIds)

    /**
     * One serialized preference writer per application, shared by every
     * controller. `controller()` is called from composables and service code
     * that may recreate controllers freely; per-controller writers would race
     * each other and leak three coroutines per controller.
     */
    @Synchronized
    internal fun sharedPreferenceWriter(context: Context): PlaybackPreferenceWriter {
        val appContext = context.applicationContext
        preferenceWriter?.takeIf { preferenceWriterContext === appContext }?.let { return it }
        preferenceWriter?.cancel()
        return PlaybackPreferenceWriter(preferenceScope, PlaybackPreferences(appContext)).also {
            preferenceWriter = it
            preferenceWriterContext = appContext
        }
    }

    fun controller(): PlaybackController {
        val context = checkNotNull(appContext) { "AndroidPlaybackRuntime is not initialized" }
        val resolver = checkNotNull(resolver) { "AndroidPlaybackRuntime is not initialized" }
        return PlaybackController(context, resolver, sharedPreferenceWriter(context))
    }
}

/** Resolves an absolute local path or a legacy app-private relative asset. */
internal fun resolvePlaybackFile(
    filesDir: File,
    storedPath: String?,
): File? =
    storedPath?.let { path ->
        File(path).let { candidate -> if (candidate.isAbsolute) candidate else File(filesDir, path) }
    }
