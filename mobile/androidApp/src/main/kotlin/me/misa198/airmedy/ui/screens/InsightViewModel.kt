package me.misa198.airmedy.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import me.misa198.airmedy.domain.ArtworkSize
import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.library.listening.AnalyticsPoint
import me.misa198.airmedy.library.listening.AnalyticsQuality
import me.misa198.airmedy.library.listening.AnalyticsService
import me.misa198.airmedy.library.listening.LibraryInsights
import me.misa198.airmedy.library.listening.ListeningInsights
import me.misa198.airmedy.library.listening.ListeningRange
import me.misa198.airmedy.library.listening.ListeningSource
import me.misa198.airmedy.library.listening.LocalListeningRepository
import me.misa198.airmedy.library.metadata.DiskArtworkCache
import me.misa198.airmedy.pairing.PairedDesktop
import me.misa198.airmedy.player.PlaybackController
import me.misa198.airmedy.player.PlaybackRequest
import me.misa198.airmedy.sync.LibraryTrack
import me.misa198.airmedy.ui.components.TrackAudioQuality

internal enum class InsightPeriod(val days: Long?) { SevenDays(7), ThirtyDays(30), All(null) }

internal sealed interface InsightSourceFilter {
    data object All : InsightSourceFilter
    data object ThisPhone : InsightSourceFilter
    data object Desktop : InsightSourceFilter
    data class Device(val id: String) : InsightSourceFilter
}

internal data class InsightSourceOption(val filter: InsightSourceFilter, val label: String? = null)

internal data class InsightPoint(val date: String, val value: Int)
internal data class InsightQuality(val quality: TrackAudioQuality, val count: Int)
internal data class InsightBreakdown(val name: String, val listenedSeconds: Int, val isOther: Boolean = false)
internal data class InsightTopArtist(val id: String, val name: String, val artworkPath: String?, val listenedSeconds: Int)
internal data class InsightTopTrack(val track: LibraryTrack, val playCount: Int, val listenedSeconds: Int)

internal data class LibraryInsightState(
    val tracks: Int = 0,
    val albums: Int = 0,
    val artists: Int = 0,
    val playlists: Int = 0,
    val bytes: Long = 0,
    val growth: List<InsightPoint> = emptyList(),
    val quality: List<InsightQuality> = emptyList(),
)

internal data class ListeningInsightState(
    val listenedSeconds: Int = 0,
    val plays: Int = 0,
    val attempts: Int = 0,
    val completed: Int = 0,
    val skipped: Int = 0,
    val stopped: Int = 0,
    val averageSessionSeconds: Int = 0,
    val streakDays: Int = 0,
    val changePercent: Double? = null,
    val activity: List<InsightPoint> = emptyList(),
    val genres: List<InsightBreakdown> = emptyList(),
    val topArtists: List<InsightTopArtist> = emptyList(),
    val topTracks: List<InsightTopTrack> = emptyList(),
)

internal data class InsightUiState(
    val libraryPeriod: InsightPeriod = InsightPeriod.SevenDays,
    val listeningPeriod: InsightPeriod = InsightPeriod.SevenDays,
    val libraryResultPeriod: InsightPeriod? = null,
    val listeningResultPeriod: InsightPeriod? = null,
    /** The source the shown listening figures were read for. */
    val listeningResultSource: InsightSourceFilter? = null,
    val sourceFilter: InsightSourceFilter = InsightSourceFilter.All,
    val sourceOptions: List<InsightSourceOption> = listOf(InsightSourceOption(InsightSourceFilter.All)),
    val desktopName: String? = null,
    val hasDesktopSource: Boolean = false,
    val hasOtherSources: Boolean = false,
    val loading: Boolean = false,
    val libraryFailed: Boolean = false,
    val listeningFailed: Boolean = false,
    val sourceFailed: Boolean = false,
    val library: LibraryInsightState = LibraryInsightState(),
    val listening: ListeningInsightState = ListeningInsightState(),
) {
    val failed: Boolean get() = libraryFailed || listeningFailed || sourceFailed
}

/** Desktop `HomeInsightsLoad`: latest request wins, failures keep the last value. */
internal class HomeInsightsLoad<Filter : Any, Value : Any> {
    @Volatile private var latest = 0L
    @Volatile private var filter: Filter? = null
    @Volatile var snapshot: Pair<Filter, Value>? = null
        private set
    @Volatile private var failed = false
    @Volatile var loading = false
        private set

    fun hasFailed(forFilter: Filter): Boolean = filter == forFilter && failed

    suspend fun load(sequence: Long, forFilter: Filter, fetch: suspend () -> Value) {
        if (!currentCoroutineContext().isActive || sequence < latest) return
        latest = sequence
        filter = forFilter
        failed = false
        loading = true
        try {
            val value = fetch()
            if (sequence == latest && currentCoroutineContext().isActive) snapshot = forFilter to value
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            if (sequence == latest) failed = true
        } finally {
            if (sequence == latest) loading = false
        }
    }
}

private data class InsightRequest(
    val sequence: Long,
    val libraryPeriod: InsightPeriod,
    val listeningPeriod: InsightPeriod,
    val source: InsightSourceFilter,
    val revision: Long,
)

private data class ListeningFilter(
    val range: ListeningRange,
    val source: ListeningSource,
    val choice: InsightSourceFilter,
)

internal class InsightViewModel(
    private val analytics: AnalyticsService,
    private val listening: LocalListeningRepository,
    private val playbackController: PlaybackController,
    private val artwork: DiskArtworkCache,
    libraryUpdates: Flow<Unit>,
    playlistChanges: Flow<Unit>,
    desktopUpdates: Flow<PairedDesktop?>,
) : ViewModel() {
    class Factory(
        private val analytics: AnalyticsService,
        private val listening: LocalListeningRepository,
        private val playbackController: PlaybackController,
        private val artwork: DiskArtworkCache,
        private val libraryUpdates: Flow<Unit>,
        private val playlistChanges: Flow<Unit>,
        private val desktopUpdates: Flow<PairedDesktop?>,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = InsightViewModel(
            analytics,
            listening,
            playbackController,
            artwork,
            libraryUpdates,
            playlistChanges,
            desktopUpdates,
        ) as T
    }

    private val libraryPeriod = MutableStateFlow(InsightPeriod.SevenDays)
    private val listeningPeriod = MutableStateFlow(InsightPeriod.SevenDays)
    private val sourceFilter = MutableStateFlow<InsightSourceFilter>(InsightSourceFilter.All)
    private val revision = MutableStateFlow(0L)
    private val _uiState = MutableStateFlow(InsightUiState())
    val uiState: StateFlow<InsightUiState> = _uiState.asStateFlow()

    private val libraryLoad = HomeInsightsLoad<InsightPeriod, LibraryInsights>()
    private val listeningLoad = HomeInsightsLoad<ListeningFilter, ListeningInsights>()
    private val requestSequence = AtomicLong(0)
    private var desktop: PairedDesktop? = null

    init {
        viewModelScope.launch {
            libraryUpdates.collect { revision.value += 1 }
        }
        viewModelScope.launch {
            playlistChanges.collect { revision.value += 1 }
        }
        viewModelScope.launch {
            listening.dailyTrackStats.collect { revision.value += 1 }
        }
        viewModelScope.launch {
            listening.dailyAttemptStats.collect { revision.value += 1 }
        }
        viewModelScope.launch {
            desktopUpdates.collect {
                desktop = it
                revision.value += 1
            }
        }
        viewModelScope.launch {
            combine(libraryPeriod, listeningPeriod, sourceFilter, revision) { library, history, source, tick ->
                InsightRequest(requestSequence.incrementAndGet(), library, history, source, tick)
            }.collect { request -> launch { refresh(request) } }
        }
    }

    fun setLibraryPeriod(value: InsightPeriod) { libraryPeriod.value = value }
    fun setListeningPeriod(value: InsightPeriod) { listeningPeriod.value = value }
    fun setSourceFilter(value: InsightSourceFilter) { sourceFilter.value = value }
    fun retry() { revision.value += 1 }

    fun playTopTrack(trackId: String) {
        val tracks = uiState.value.listening.topTracks.map { it.track }
        val index = tracks.indexOfFirst { it.id == trackId }
        if (index >= 0) playbackController.play(PlaybackRequest(tracks.map { it.id }, index))
    }

    /**
     * Runs on the main dispatcher, where requests are numbered and the load
     * state lives, so the latest-request check and the publish cannot be split.
     * Only the reads move to IO.
     */
    private suspend fun refresh(request: InsightRequest) {
        val sequence = request.sequence
        val identity: String
        val sources: List<String>
        try {
            identity = withContext(Dispatchers.IO) { listening.thisDeviceId() }
            sources = withContext(Dispatchers.IO) { listening.sources() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            publishSourceFailure(request)
            return
        }
        // A read overtaken by a newer request may hold an outdated source list,
        // which must not reset the choice.
        if (sequence != requestSequence.get()) return
        val paired = desktop
        val desktopId = paired?.desktopId
        val otherSources = sources.filter { it != identity && it != desktopId }
        val options = buildList<InsightSourceOption> {
            add(InsightSourceOption(InsightSourceFilter.All))
            add(InsightSourceOption(InsightSourceFilter.ThisPhone))
            if (desktopId != null) add(InsightSourceOption(InsightSourceFilter.Desktop))
            otherSources.forEach { add(InsightSourceOption(InsightSourceFilter.Device(it), it)) }
        }
        val source = request.source.takeIf { selected -> options.any { it.filter == selected } }
            ?: InsightSourceFilter.All
        if (sourceFilter.value == request.source && source != request.source) sourceFilter.value = source
        val listeningRange = request.listeningPeriod.toRange()
        val listeningSource = when (source) {
            InsightSourceFilter.All -> ListeningSource.All
            InsightSourceFilter.ThisPhone -> ListeningSource.ThisDevice
            InsightSourceFilter.Desktop -> ListeningSource.Device(checkNotNull(desktopId))
            is InsightSourceFilter.Device -> ListeningSource.Device(source.id)
        }
        val listeningFilter = ListeningFilter(listeningRange, listeningSource, source)
        libraryLoad.load(sequence, request.libraryPeriod) {
            withContext(Dispatchers.IO) { analytics.libraryInsights(request.libraryPeriod.toRange()) }
        }
        listeningLoad.load(sequence, listeningFilter) {
            withContext(Dispatchers.IO) { analytics.listeningInsights(listeningRange, listeningSource, identity) }
        }
        val librarySnapshot = libraryLoad.snapshot
        val listeningSnapshot = listeningLoad.snapshot
        val loading = libraryLoad.loading || listeningLoad.loading
        val libraryFailed = libraryLoad.hasFailed(request.libraryPeriod)
        val listeningFailed = listeningLoad.hasFailed(listeningFilter)
        // Building the state checks artwork files.
        val next = withContext(Dispatchers.IO) {
            buildInsightUiState(
                library = librarySnapshot?.second,
                listening = listeningSnapshot?.second,
                libraryPeriod = request.libraryPeriod,
                listeningPeriod = request.listeningPeriod,
                libraryResultPeriod = librarySnapshot?.first,
                listeningResultPeriod = listeningSnapshot?.first?.range?.toPeriod(),
                listeningResultSource = listeningSnapshot?.first?.choice,
                source = source,
                sourceOptions = options,
                desktopName = paired?.displayName,
                hasDesktopSource = desktopId != null,
                hasOtherSources = otherSources.isNotEmpty(),
                loading = loading,
                libraryFailed = libraryFailed,
                listeningFailed = listeningFailed,
                artworkPath = { key -> artwork.artworkFile(key, ArtworkSize.Small)?.absolutePath },
            )
        }
        // A slow read must not publish a choice the user already replaced.
        if (sequence != requestSequence.get() ||
            source != sourceFilter.value ||
            request.libraryPeriod != libraryPeriod.value ||
            request.listeningPeriod != listeningPeriod.value
        ) return
        _uiState.value = next
    }

    private fun publishSourceFailure(request: InsightRequest) {
        if (request.sequence != requestSequence.get()) return
        _uiState.value = _uiState.value.copy(
            libraryPeriod = request.libraryPeriod,
            listeningPeriod = request.listeningPeriod,
            sourceFilter = sourceFilter.value,
            sourceFailed = true,
            loading = false,
        )
    }
}

private fun InsightPeriod.toRange(): ListeningRange = when (this) {
    InsightPeriod.SevenDays -> ListeningRange.SEVEN_DAYS
    InsightPeriod.ThirtyDays -> ListeningRange.THIRTY_DAYS
    InsightPeriod.All -> ListeningRange.ALL
}

private fun ListeningRange.toPeriod(): InsightPeriod = when (this) {
    ListeningRange.SEVEN_DAYS -> InsightPeriod.SevenDays
    ListeningRange.THIRTY_DAYS -> InsightPeriod.ThirtyDays
    ListeningRange.ALL -> InsightPeriod.All
}

internal fun buildInsightUiState(
    library: LibraryInsights?,
    listening: ListeningInsights?,
    libraryPeriod: InsightPeriod,
    listeningPeriod: InsightPeriod,
    source: InsightSourceFilter,
    libraryResultPeriod: InsightPeriod? = null,
    listeningResultPeriod: InsightPeriod? = null,
    listeningResultSource: InsightSourceFilter? = null,
    sourceOptions: List<InsightSourceOption> = listOf(InsightSourceOption(InsightSourceFilter.All)),
    desktopName: String? = null,
    hasDesktopSource: Boolean = false,
    hasOtherSources: Boolean = false,
    loading: Boolean = false,
    libraryFailed: Boolean = false,
    listeningFailed: Boolean = false,
    sourceFailed: Boolean = false,
    artworkPath: (String) -> String? = { null },
): InsightUiState = InsightUiState(
    libraryPeriod = libraryPeriod,
    listeningPeriod = listeningPeriod,
    libraryResultPeriod = libraryResultPeriod,
    listeningResultPeriod = listeningResultPeriod,
    listeningResultSource = listeningResultSource,
    sourceFilter = source,
    sourceOptions = sourceOptions,
    desktopName = desktopName,
    hasDesktopSource = hasDesktopSource,
    hasOtherSources = hasOtherSources,
    loading = loading,
    libraryFailed = libraryFailed,
    listeningFailed = listeningFailed,
    sourceFailed = sourceFailed,
    library = library?.toState() ?: LibraryInsightState(),
    listening = listening?.toState(artworkPath) ?: ListeningInsightState(),
)

private fun LibraryInsights.toState(): LibraryInsightState = LibraryInsightState(
    tracks = tracks,
    albums = albums,
    artists = artists,
    playlists = playlists,
    bytes = bytes,
    growth = growth.map(AnalyticsPoint::toPoint),
    quality = quality.entries
        .sortedWith(compareByDescending<Map.Entry<AnalyticsQuality, Int>> { it.value }.thenBy { it.key.name })
        .map { InsightQuality(it.key.toUiQuality(), it.value) },
)

private fun AnalyticsPoint.toPoint(): InsightPoint = InsightPoint(date, value)

private fun AnalyticsQuality.toUiQuality(): TrackAudioQuality = when (this) {
    AnalyticsQuality.Lossy -> TrackAudioQuality.Lossy
    AnalyticsQuality.Lossless -> TrackAudioQuality.Lossless
    AnalyticsQuality.HiRes -> TrackAudioQuality.HiRes
    AnalyticsQuality.Dsd -> TrackAudioQuality.Dsd
    AnalyticsQuality.Unknown -> TrackAudioQuality.Unknown
}

private fun ListeningInsights.toState(artworkPath: (String) -> String?): ListeningInsightState {
    val outcomes = outcomes
    return ListeningInsightState(
        listenedSeconds = seconds,
        plays = plays,
        attempts = outcomes.values.sum(),
        completed = outcomes[me.misa198.airmedy.library.listening.PlaybackEndReason.COMPLETED] ?: 0,
        skipped = outcomes[me.misa198.airmedy.library.listening.PlaybackEndReason.SKIPPED] ?: 0,
        stopped = outcomes[me.misa198.airmedy.library.listening.PlaybackEndReason.STOPPED] ?: 0,
        averageSessionSeconds = averageSessionSeconds ?: 0,
        streakDays = streak,
        changePercent = change?.times(100),
        activity = activity.map(AnalyticsPoint::toPoint),
        genres = genres.map { InsightBreakdown(it.name, it.seconds, isOther = it.id == null) },
        topArtists = topArtists.map {
            InsightTopArtist(it.id, it.name, it.artworkKey.takeIf(String::isNotBlank)?.let(artworkPath), it.seconds)
        },
        topTracks = topTracks.map { ranked ->
            InsightTopTrack(
                track = ranked.track.toLibraryTrack(artworkPath),
                playCount = ranked.plays,
                listenedSeconds = ranked.seconds,
            )
        },
    )
}

private fun Track.toLibraryTrack(artworkPath: (String) -> String?): LibraryTrack = LibraryTrack(
    id = id,
    title = title,
    artists = artists.joinToString(", ") { it.name },
    album = albumTitle,
    albumId = albumID.orEmpty(),
    artworkPath = artworkKey.takeIf(String::isNotBlank)?.let(artworkPath),
    duration = duration,
)
