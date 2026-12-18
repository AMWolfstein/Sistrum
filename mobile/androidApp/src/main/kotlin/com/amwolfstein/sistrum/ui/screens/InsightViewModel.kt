package com.amwolfstein.sistrum.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.amwolfstein.sistrum.domain.ArtworkSize
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.listening.AnalyticsPoint
import com.amwolfstein.sistrum.library.listening.AnalyticsQuality
import com.amwolfstein.sistrum.library.listening.AnalyticsService
import com.amwolfstein.sistrum.library.listening.LibraryInsights
import com.amwolfstein.sistrum.library.listening.ListeningInsights
import com.amwolfstein.sistrum.library.listening.ListeningRange
import com.amwolfstein.sistrum.library.listening.LocalListeningRepository
import com.amwolfstein.sistrum.library.metadata.DiskArtworkCache
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.player.PlaybackController
import com.amwolfstein.sistrum.player.PlaybackRequest
import com.amwolfstein.sistrum.ui.components.TrackAudioQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

internal enum class InsightPeriod(
    val days: Long?,
) {
    SevenDays(7),
    ThirtyDays(30),
    All(null),
}

internal data class InsightPoint(
    val date: String,
    val value: Int,
)

internal data class InsightQuality(
    val quality: TrackAudioQuality,
    val count: Int,
)

internal data class InsightBreakdown(
    val name: String,
    val listenedSeconds: Int,
    val isOther: Boolean = false,
)

internal data class InsightTopArtist(
    val id: String,
    val name: String,
    val artworkPath: String?,
    val listenedSeconds: Int,
)

internal data class InsightTopTrack(
    val track: LibraryTrack,
    val playCount: Int,
    val listenedSeconds: Int,
)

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

    suspend fun load(
        sequence: Long,
        forFilter: Filter,
        fetch: suspend () -> Value,
    ) {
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
    val revision: Long,
)

internal class InsightViewModel(
    private val analytics: AnalyticsService,
    private val listening: LocalListeningRepository,
    private val playbackController: PlaybackController,
    private val artwork: DiskArtworkCache,
    libraryUpdates: Flow<Unit>,
    playlistChanges: Flow<Unit>,
) : ViewModel() {
    class Factory(
        private val analytics: AnalyticsService,
        private val listening: LocalListeningRepository,
        private val playbackController: PlaybackController,
        private val artwork: DiskArtworkCache,
        private val libraryUpdates: Flow<Unit>,
        private val playlistChanges: Flow<Unit>,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            InsightViewModel(
                analytics,
                listening,
                playbackController,
                artwork,
                libraryUpdates,
                playlistChanges,
            ) as T
    }

    private val libraryPeriod = MutableStateFlow(InsightPeriod.SevenDays)
    private val listeningPeriod = MutableStateFlow(InsightPeriod.SevenDays)
    private val revision = MutableStateFlow(0L)
    private val _uiState = MutableStateFlow(InsightUiState())
    val uiState: StateFlow<InsightUiState> = _uiState.asStateFlow()

    private val libraryLoad = HomeInsightsLoad<InsightPeriod, LibraryInsights>()
    private val listeningLoad = HomeInsightsLoad<ListeningRange, ListeningInsights>()
    private val requestSequence = AtomicLong(0)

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
            combine(libraryPeriod, listeningPeriod, revision) { library, history, tick ->
                InsightRequest(requestSequence.incrementAndGet(), library, history, tick)
            }.collect { request -> launch { refresh(request) } }
        }
    }

    fun setLibraryPeriod(value: InsightPeriod) {
        libraryPeriod.value = value
    }

    fun setListeningPeriod(value: InsightPeriod) {
        listeningPeriod.value = value
    }

    fun retry() {
        revision.value += 1
    }

    fun playTopTrack(trackId: String) {
        val tracks =
            uiState.value.listening.topTracks
                .map { it.track }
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
        try {
            identity = withContext(Dispatchers.IO) { listening.thisDeviceId() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            publishSourceFailure(request)
            return
        }
        if (sequence != requestSequence.get()) return
        val listeningRange = request.listeningPeriod.toRange()
        libraryLoad.load(sequence, request.libraryPeriod) {
            withContext(Dispatchers.IO) { analytics.libraryInsights(request.libraryPeriod.toRange()) }
        }
        listeningLoad.load(sequence, listeningRange) {
            withContext(Dispatchers.IO) { analytics.listeningInsights(listeningRange, identity) }
        }
        val librarySnapshot = libraryLoad.snapshot
        val listeningSnapshot = listeningLoad.snapshot
        val loading = libraryLoad.loading || listeningLoad.loading
        val libraryFailed = libraryLoad.hasFailed(request.libraryPeriod)
        val listeningFailed = listeningLoad.hasFailed(listeningRange)
        // Building the state checks artwork files.
        val next =
            withContext(Dispatchers.IO) {
                buildInsightUiState(
                    library = librarySnapshot?.second,
                    listening = listeningSnapshot?.second,
                    libraryPeriod = request.libraryPeriod,
                    listeningPeriod = request.listeningPeriod,
                    libraryResultPeriod = librarySnapshot?.first,
                    listeningResultPeriod = listeningSnapshot?.first?.toPeriod(),
                    loading = loading,
                    libraryFailed = libraryFailed,
                    listeningFailed = listeningFailed,
                    artworkPath = { key -> artwork.artworkFile(key, ArtworkSize.Small)?.absolutePath },
                )
            }
        // A slow read must not publish a choice the user already replaced.
        if (sequence != requestSequence.get() ||
            request.libraryPeriod != libraryPeriod.value ||
            request.listeningPeriod != listeningPeriod.value
        ) {
            return
        }
        _uiState.value = next
    }

    private fun publishSourceFailure(request: InsightRequest) {
        if (request.sequence != requestSequence.get()) return
        _uiState.value =
            _uiState.value.copy(
                libraryPeriod = request.libraryPeriod,
                listeningPeriod = request.listeningPeriod,
                sourceFailed = true,
                loading = false,
            )
    }
}

private fun InsightPeriod.toRange(): ListeningRange =
    when (this) {
        InsightPeriod.SevenDays -> ListeningRange.SEVEN_DAYS
        InsightPeriod.ThirtyDays -> ListeningRange.THIRTY_DAYS
        InsightPeriod.All -> ListeningRange.ALL
    }

private fun ListeningRange.toPeriod(): InsightPeriod =
    when (this) {
        ListeningRange.SEVEN_DAYS -> InsightPeriod.SevenDays
        ListeningRange.THIRTY_DAYS -> InsightPeriod.ThirtyDays
        ListeningRange.ALL -> InsightPeriod.All
    }

internal fun buildInsightUiState(
    library: LibraryInsights?,
    listening: ListeningInsights?,
    libraryPeriod: InsightPeriod,
    listeningPeriod: InsightPeriod,
    libraryResultPeriod: InsightPeriod? = null,
    listeningResultPeriod: InsightPeriod? = null,
    loading: Boolean = false,
    libraryFailed: Boolean = false,
    listeningFailed: Boolean = false,
    sourceFailed: Boolean = false,
    artworkPath: (String) -> String? = { null },
): InsightUiState =
    InsightUiState(
        libraryPeriod = libraryPeriod,
        listeningPeriod = listeningPeriod,
        libraryResultPeriod = libraryResultPeriod,
        listeningResultPeriod = listeningResultPeriod,
        loading = loading,
        libraryFailed = libraryFailed,
        listeningFailed = listeningFailed,
        sourceFailed = sourceFailed,
        library = library?.toState() ?: LibraryInsightState(),
        listening = listening?.toState(artworkPath) ?: ListeningInsightState(),
    )

private fun LibraryInsights.toState(): LibraryInsightState =
    LibraryInsightState(
        tracks = tracks,
        albums = albums,
        artists = artists,
        playlists = playlists,
        bytes = bytes,
        growth = growth.map(AnalyticsPoint::toPoint),
        quality =
            quality.entries
                .sortedWith(compareByDescending<Map.Entry<AnalyticsQuality, Int>> { it.value }.thenBy { it.key.name })
                .map { InsightQuality(it.key.toUiQuality(), it.value) },
    )

private fun AnalyticsPoint.toPoint(): InsightPoint = InsightPoint(date, value)

private fun AnalyticsQuality.toUiQuality(): TrackAudioQuality =
    when (this) {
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
        completed = outcomes[com.amwolfstein.sistrum.library.listening.PlaybackEndReason.COMPLETED] ?: 0,
        skipped = outcomes[com.amwolfstein.sistrum.library.listening.PlaybackEndReason.SKIPPED] ?: 0,
        stopped = outcomes[com.amwolfstein.sistrum.library.listening.PlaybackEndReason.STOPPED] ?: 0,
        averageSessionSeconds = averageSessionSeconds ?: 0,
        streakDays = streak,
        changePercent = change?.times(100),
        activity = activity.map(AnalyticsPoint::toPoint),
        genres = genres.map { InsightBreakdown(it.name, it.seconds, isOther = it.id == null) },
        topArtists =
            topArtists.map {
                InsightTopArtist(it.id, it.name, it.artworkKey.takeIf(String::isNotBlank)?.let(artworkPath), it.seconds)
            },
        topTracks =
            topTracks.map { ranked ->
                InsightTopTrack(
                    track = ranked.track.toLibraryTrack(artworkPath),
                    playCount = ranked.plays,
                    listenedSeconds = ranked.seconds,
                )
            },
    )
}

private fun Track.toLibraryTrack(artworkPath: (String) -> String?): LibraryTrack =
    LibraryTrack(
        id = id,
        title = title,
        artists = artists.joinToString(", ") { it.name },
        album = albumTitle,
        albumId = albumID.orEmpty(),
        artworkPath = artworkKey.takeIf(String::isNotBlank)?.let(artworkPath),
        duration = duration,
    )
