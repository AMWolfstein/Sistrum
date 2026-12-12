package me.misa198.airmedy.library.scan

import android.content.Context
import java.io.File
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.misa198.airmedy.BuildConfig
import me.misa198.airmedy.library.Md5LibraryIdentity
import me.misa198.airmedy.library.artwork.ArtworkPalettePublisher
import me.misa198.airmedy.library.artwork.ArtworkPaletteReader
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.library.metadata.TagLibMetadataExtractor
import me.misa198.airmedy.library.storage.LibraryGraph
import me.misa198.airmedy.library.storage.StoragePaths

/**
 * One app-scoped scanner. The database graph is published by
 * `LibraryBootstrap`; the scanner is built only after the storage layer is
 * Ready, and foreground work and WorkManager share this same instance.
 */
/** Application surface used by scan services; test hosts can supply a fixed runtime. */
internal interface LibraryRuntimeHost {
    val libraryRuntime: AndroidLibraryRuntime
}

internal open class AndroidLibraryRuntime(
    context: Context,
    private val onTracksDeleted: suspend (Set<String>) -> Unit = {},
    private val onFavoriteChanged: suspend (FavoriteChange) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ready = CompletableDeferred<LibraryService>()
    private val dataDirectory = StoragePaths
        .databaseFile(appContext.filesDir, BuildConfig.FLAVOR == "dev")
        .parentFile
        ?: appContext.filesDir

    /** The one content-addressed artwork cache shared by scanning and palette reads. */
    internal val artworkDirectory: File = File(dataDirectory, "artwork")
    internal val artworkCache: DiskArtworkCache = DiskArtworkCache(artworkDirectory)
    internal val artworkPalette: ArtworkPaletteReader = ArtworkPaletteReader(artworkDirectory)
    internal val palettePublisher: ArtworkPalettePublisher =
        ArtworkPalettePublisher(artworkPalette, scope) { artworkPalette.paletteForFile(it) }

    @Volatile private var instance: LibraryService? = null

    open val service: LibraryService? get() = instance

    fun attach(graph: LibraryGraph) {
        val existing = instance
        if (existing != null) {
            if (!ready.isCompleted) ready.complete(existing)
            return
        }
        val scan = LibraryService(
            repository = graph.library,
            files = SafFolderFiles(appContext),
            extractor = TagLibMetadataExtractor(),
            artwork = artworkCache,
            identity = Md5LibraryIdentity::id,
            scheduling = WorkManagerScanScheduling(appContext),
            foregroundOwner = ServiceForegroundScanOwner(appContext),
            onTracksDeleted = onTracksDeleted,
            onFavoriteChanged = onFavoriteChanged,
        )
        instance = scan
        scope.launch {
            try {
                scan.start()
                ready.complete(scan)
            } catch (failure: Throwable) {
                ready.completeExceptionally(failure)
            }
        }
    }

    open suspend fun awaitService(): LibraryService? = try {
        withTimeoutOrNull(2.minutes) { ready.await() }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The bootstrap reports the real startup error. WorkManager/foreground
        // callers just need a bounded null so they can retry or stop.
        null
    }
}
