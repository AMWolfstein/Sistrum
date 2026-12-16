package com.amwolfstein.sistrum.library.listening

import com.amwolfstein.sistrum.domain.Track

/** Why a playback attempt ended; names match the desktop sync wire values. */
internal enum class PlaybackEndReason(val wireValue: String) {
    COMPLETED("completed"),
    SKIPPED("skipped"),
    STOPPED("stopped"),
    ;

    companion object {
        fun fromWire(value: String?): PlaybackEndReason? = entries.firstOrNull { it.wireValue == value }
    }
}

/** A continuous span of audible listening for one track. */
internal data class ListeningSession(
    val id: String,
    val trackId: String,
    val startedAt: Long,
    val endedAt: Long,
    val listenedSeconds: Int,
    val qualifiedPlay: Boolean,
)

/** One logical selection of a track; survives pause and resume. */
internal data class PlaybackAttempt(
    val id: String,
    val trackId: String,
    val startedAt: Long,
    val startPositionMs: Long,
    val endedAt: Long? = null,
    val listenedSeconds: Int = 0,
    val endReason: PlaybackEndReason? = null,
)

/** Side effects produced by [PlaybackListeningTracker]. */
internal sealed interface ListeningEffect {
    data class Session(val value: ListeningSession) : ListeningEffect
    data class AttemptStarted(val value: PlaybackAttempt) : ListeningEffect
    data class AttemptFinished(val value: PlaybackAttempt) : ListeningEffect

    /** The track crossed the play threshold: increment its library play count. */
    data class PlayCounted(val trackId: String) : ListeningEffect

    /** Desktop now-playing threshold (3 s of confirmed playback). */
    data class NowPlaying(val trackId: String) : ListeningEffect

    /** Desktop scrobble threshold; [startedAt] is adjusted for seeks. */
    data class Scrobble(val trackId: String, val startedAt: Long) : ListeningEffect
}

internal interface ScrobbleSink {
    fun nowPlaying(trackId: String)
    fun scrobble(trackId: String, startedAt: Long)
}

/** Durable listening-history write side (desktop `ListeningRepository`). */
internal interface ListeningRepository {
    suspend fun recordSession(session: ListeningSession)
    suspend fun recordAttemptStart(attempt: PlaybackAttempt)
    suspend fun finalizeAttempt(attempt: PlaybackAttempt)
    suspend fun incrementPlayCount(trackId: String)
    suspend fun recoverOpenAttempts()
    suspend fun cleanupListening(before: Long)
}

internal enum class ListeningRange(val wireValue: String, val dayCount: Int?) {
    SEVEN_DAYS("7d", 7),
    THIRTY_DAYS("30d", 30),
    ALL("all", null),
}

/** Desktop `ListeningSource`; [THIS_DEVICE] is this phone, [device] another source. */
internal sealed interface ListeningSource {
    data object All : ListeningSource
    data object ThisDevice : ListeningSource
    data class Device(val id: String) : ListeningSource

    /** Android form of the desktop device picker: every source outside this device and its desktop. */
    data class Others(val ids: Set<String>) : ListeningSource
}

internal data class AnalyticsPoint(val date: String, val value: Int)

internal enum class AnalyticsQuality { Lossy, Lossless, HiRes, Dsd, Unknown }

internal data class LibraryInsights(
    val tracks: Int,
    val albums: Int,
    val artists: Int,
    val playlists: Int,
    val bytes: Long,
    val growth: List<AnalyticsPoint>,
    val quality: Map<AnalyticsQuality, Int>,
)

internal data class ListeningInsights(
    val seconds: Int,
    val plays: Int,
    val streak: Int,
    /** Relative change from the previous period, e.g. 0.25 for 25%. */
    val change: Double?,
    val activity: List<AnalyticsPoint>,
    val outcomes: Map<PlaybackEndReason, Int>,
    val averageSessionSeconds: Int?,
    val genres: List<Genre>,
    val topArtists: List<Artist>,
    val topTracks: List<RankedTrack>,
) {
    data class Genre(
        /** A null ID denotes the aggregate of the remaining genres. */
        val id: String?,
        val name: String,
        val seconds: Int,
    )

    data class Artist(
        val id: String,
        val name: String,
        val artworkKey: String,
        val seconds: Int,
    )

    data class RankedTrack(
        val track: Track,
        val plays: Int,
        val seconds: Int,
    )
}

internal interface AnalyticsRepository {
    suspend fun libraryInsights(range: ListeningRange, now: Long): LibraryInsights
    suspend fun listeningInsights(range: ListeningRange, sourceIds: Set<String>?, now: Long): ListeningInsights
}

internal class AnalyticsService(
    private val repository: AnalyticsRepository,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun libraryInsights(range: ListeningRange): LibraryInsights =
        repository.libraryInsights(range, now())

    suspend fun listeningInsights(range: ListeningRange, source: ListeningSource, thisDeviceId: String): ListeningInsights {
        val sourceIds = when (source) {
            ListeningSource.All -> null
            ListeningSource.ThisDevice -> setOf(thisDeviceId)
            is ListeningSource.Device -> setOf(source.id)
            is ListeningSource.Others -> source.ids
        }
        return repository.listeningInsights(range, sourceIds, now())
    }
}
