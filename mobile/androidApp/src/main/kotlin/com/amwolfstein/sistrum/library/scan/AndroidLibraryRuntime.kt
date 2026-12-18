package com.amwolfstein.sistrum.library.scan

import android.content.Context
import com.amwolfstein.sistrum.BuildConfig
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.analysis.AnalysisForeground
import com.amwolfstein.sistrum.library.analysis.AnalysisPowerMonitor
import com.amwolfstein.sistrum.library.analysis.AnalysisService
import com.amwolfstein.sistrum.library.analysis.NativeAudioAnalyzer
import com.amwolfstein.sistrum.library.artwork.ArtworkPalettePublisher
import com.amwolfstein.sistrum.library.artwork.ArtworkPaletteReader
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.metadata.MetadataRecoveryGate
import com.amwolfstein.sistrum.library.metadata.TagLibMetadataExtractor
import com.amwolfstein.sistrum.library.storage.LibraryGraph
import com.amwolfstein.sistrum.library.storage.LocalAnalysisRepository
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.StoragePaths
import com.amwolfstein.sistrum.player.NormalizationPreferences
import com.amwolfstein.sistrum.player.PlaybackAnalysisEvents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * One app-scoped scanner. The database graph is published by
 * `LibraryBootstrap`; the scanner is built only after the storage layer is
 * Ready, and foreground work and WorkManager share this same instance.
 */

/** Application surface used by scan services; test hosts can supply a fixed runtime. */
internal interface LibraryRuntimeHost {
    val libraryRuntime: AndroidLibraryRuntime

    /** The one library repository owned by the application graph. */
    val libraryRepository: LocalLibraryRepository
}

internal open class AndroidLibraryRuntime(
    context: Context,
    private val onTracksDeleted: suspend (Set<String>) -> Unit = {},
    private val onFavoriteChanged: suspend (FavoriteChange) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ready = CompletableDeferred<LibraryService>()
    private val dataDirectory =
        StoragePaths
            .databaseFile(appContext.filesDir, BuildConfig.FLAVOR == "dev")
            .parentFile
            ?: appContext.filesDir

    /** The one content-addressed artwork cache shared by scanning and palette reads. */
    internal val artworkDirectory: File = File(dataDirectory, "artwork")
    internal val artworkCache: DiskArtworkCache = DiskArtworkCache(artworkDirectory)
    internal val artworkPalette: ArtworkPaletteReader = ArtworkPaletteReader(artworkDirectory)
    internal val palettePublisher: ArtworkPalettePublisher =
        ArtworkPalettePublisher(artworkPalette, scope) { artworkPalette.paletteForFile(it) }

    internal val metadataEditRegistry =
        com.amwolfstein.sistrum.library.metadata
            .MetadataEditRegistry()

    @Volatile private var instance: LibraryService? = null

    @Volatile private var analysisInstance: AnalysisService? = null
    private val analysisEnabledState = MutableStateFlow<Boolean?>(null)

    private val analysisOffCountState = MutableStateFlow(0)

    open val service: LibraryService? get() = instance

    /** Publishes a metadata edit made outside a folder scan. */
    internal suspend fun notifyMetadataChanged() {
        instance?.notifyExternalEdit()
    }

    /** The one on-device analysis service (desktop `AppBootstrap.analysis`). */
    open val analysis: AnalysisService? get() = analysisInstance

    /**
     * Last saved "Analyze library" value; playback settings gate normalization
     * on it. Null until the analysis service has loaded its settings.
     */
    val analysisEnabled: StateFlow<Boolean?> = analysisEnabledState.asStateFlow()

    /**
     * Grows every time the switch is published off. Work that started before the
     * latest "off" stays stale even after analysis is turned on again.
     */
    val analysisOffCount: StateFlow<Int> = analysisOffCountState.asStateFlow()

    private fun publishAnalysisEnabled(value: Boolean?) {
        if (value == false) analysisOffCountState.update { it + 1 }
        analysisEnabledState.value = value
    }

    /**
     * The switch is already committed off in SQLite. Publish that before the
     * slower linked preference write, so nothing acts on the old value meanwhile.
     */
    internal suspend fun analysisCommittedOff(savePreference: suspend () -> Unit) {
        publishAnalysisEnabled(false)
        savePreference()
    }

    /** Lets tests flip the live switch inside a race window. */
    internal fun publishAnalysisEnabledForTest(value: Boolean?) = publishAnalysisEnabled(value)

    fun attach(graph: LibraryGraph) {
        val existing = instance
        if (existing != null) {
            if (!ready.isCompleted) ready.complete(existing)
            return
        }
        val gate = appContext as? MetadataRecoveryGate
        val files = RecoveryGatedFiles(SafFolderFiles(appContext)) { gate?.awaitRecovery(it) }
        val analysis =
            AnalysisService(
                repository =
                    LocalAnalysisRepository(
                        database = graph.database,
                        // Desktop clears playback normalization in the same transaction.
                        onAnalysisDisabled = { analysisCommittedOff { NormalizationPreferences(appContext).disable() } },
                    ),
                analyzer = NativeAudioAnalyzer(),
                files = files,
                onEnabledChanged = { publishAnalysisEnabled(it) },
                onAnalysisResultsChanged = { PlaybackAnalysisEvents.resultsChanged() },
                // REFERENCE "Long analysis and scans": no foreground owner, no
                // long analysis. Tracks stay pending when Android refuses it.
                foreground = AnalysisForeground.owner(appContext),
            )
        analysisInstance = analysis
        val scan =
            LibraryService(
                repository = graph.library,
                files = files,
                extractor = TagLibMetadataExtractor(),
                artwork = artworkCache,
                identity = Md5LibraryIdentity::id,
                scheduling = WorkManagerScanScheduling(appContext),
                foregroundOwner = ServiceForegroundScanOwner(appContext),
                onTracksDeleted = onTracksDeleted,
                onFavoriteChanged = onFavoriteChanged,
                onChanged = { analysis.libraryChanged() },
                editRegistry = metadataEditRegistry,
            )
        instance = scan
        // D-16 Android form: battery saver or severe thermal status pauses analysis.
        val throttled = MutableStateFlow(false)
        AnalysisPowerMonitor(appContext) { throttled.value = it }.start()
        scope.launch { throttled.collect { analysis.setThrottled(it) } }
        scope.launch {
            try {
                // Desktop order: analysis.start() before library.start().
                analysis.start()
                publishAnalysisEnabled(analysis.currentSettings().enabled)
                scan.start()
                ready.complete(scan)
            } catch (failure: Throwable) {
                ready.completeExceptionally(failure)
            }
        }
    }

    open suspend fun awaitService(): LibraryService? =
        try {
            withTimeoutOrNull(2.minutes) { ready.await() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The bootstrap reports the real startup error. WorkManager/foreground
            // callers just need a bounded null so they can retry or stop.
            null
        }

    /** The analysis service once it has started (desktop bootstrap order). */
    open suspend fun awaitAnalysis(): AnalysisService? = if (awaitService() != null) analysis else null
}
