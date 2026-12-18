package com.amwolfstein.sistrum.ui.screens

import com.amwolfstein.sistrum.domain.ArtistReference
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.listening.AnalyticsPoint
import com.amwolfstein.sistrum.library.listening.AnalyticsQuality
import com.amwolfstein.sistrum.library.listening.LibraryInsights
import com.amwolfstein.sistrum.library.listening.ListeningInsights
import com.amwolfstein.sistrum.library.listening.PlaybackEndReason
import com.amwolfstein.sistrum.ui.components.TrackAudioQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightViewModelTest {
    private val library =
        LibraryInsights(
            tracks = 3,
            albums = 2,
            artists = 3,
            playlists = 1,
            bytes = 6_000,
            growth = (3..9).map { AnalyticsPoint("2026-01-0$it", it) },
            quality =
                mapOf(
                    AnalyticsQuality.HiRes to 1,
                    AnalyticsQuality.Lossy to 1,
                    AnalyticsQuality.Unknown to 0,
                ),
        )
    private val listening =
        ListeningInsights(
            seconds = 960,
            plays = 6,
            streak = 3,
            change = 2.2,
            activity = (4..10).map { AnalyticsPoint("2026-01-${it.toString().padStart(2, '0')}", it) },
            outcomes =
                mapOf(
                    PlaybackEndReason.COMPLETED to 1,
                    PlaybackEndReason.SKIPPED to 1,
                    PlaybackEndReason.STOPPED to 0,
                ),
            averageSessionSeconds = 233,
            genres =
                listOf(
                    ListeningInsights.Genre("Rock", "Rock", 400),
                    ListeningInsights.Genre(null, "", 100),
                ),
            topArtists = listOf(ListeningInsights.Artist("artist-a", "Artist A", "", 600)),
            topTracks =
                listOf(
                    ListeningInsights.RankedTrack(track("one", "Artist A"), 3, 600),
                    ListeningInsights.RankedTrack(track("two", "Artist B"), 2, 300),
                    ListeningInsights.RankedTrack(track("three", "Artist C"), 1, 60),
                ),
        )

    @Test
    fun mirrorsDesktopListeningCalculationsAndRankings() {
        val state =
            buildInsightUiState(
                library,
                listening,
                InsightPeriod.SevenDays,
                InsightPeriod.SevenDays,
            )

        assertEquals(960, state.listening.listenedSeconds)
        assertEquals(6, state.listening.plays)
        assertEquals(3, state.listening.streakDays)
        assertEquals(233, state.listening.averageSessionSeconds)
        assertEquals(220.0, state.listening.changePercent!!, 0.01)
        assertEquals(listOf("one", "two", "three"), state.listening.topTracks.map { it.track.id })
        assertEquals(
            "Artist A",
            state.listening.topArtists
                .first()
                .name,
        )
        assertTrue(
            state.listening.genres
                .last()
                .isOther,
        )
        assertEquals(7, state.listening.activity.size)
    }

    @Test
    fun libraryProjectionUsesTheMirroredSnapshot() {
        val state =
            buildInsightUiState(
                library,
                listening,
                InsightPeriod.SevenDays,
                InsightPeriod.SevenDays,
            )

        assertEquals(960, state.listening.listenedSeconds)
        assertEquals(3, state.listening.streakDays)
        assertEquals(3, state.library.tracks)
        assertEquals(2, state.library.albums)
        assertEquals(1, state.library.playlists)
        assertEquals(6_000, state.library.bytes)
        assertEquals(
            9,
            state.library.growth
                .last()
                .value,
        )
        assertEquals(
            1,
            state.library.quality
                .first { it.quality == TrackAudioQuality.HiRes }
                .count,
        )
        assertEquals(
            1,
            state.library.quality
                .first { it.quality == TrackAudioQuality.Lossy }
                .count,
        )
    }

    @Test
    fun longerListeningRangesKeepTheActivityData() {
        listOf(InsightPeriod.ThirtyDays, InsightPeriod.All).forEach { period ->
            val state =
                buildInsightUiState(
                    library,
                    listening.copy(activity = listOf(AnalyticsPoint("2026-01-01", 10))),
                    InsightPeriod.SevenDays,
                    period,
                )

            assertTrue(state.listening.listenedSeconds > 0)
            assertTrue(state.listening.activity.any { it.value > 0 })
        }
    }

    private fun track(
        id: String,
        artist: String,
    ) = Track(
        id = id,
        path = "/Music/$id.mp3",
        title = id,
        artists = mutableListOf(ArtistReference("artist-$id", artist)),
        duration = 200,
    )
}
