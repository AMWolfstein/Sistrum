package com.amwolfstein.sistrum

import android.app.Application
import androidx.compose.ui.unit.dp
import com.amwolfstein.sistrum.domain.Album
import com.amwolfstein.sistrum.domain.LibraryPolicy
import com.amwolfstein.sistrum.domain.LibrarySettings
import com.amwolfstein.sistrum.domain.MetadataRead
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.library.Md5LibraryIdentity
import com.amwolfstein.sistrum.library.model.LibraryTrack
import com.amwolfstein.sistrum.library.storage.LocalLibraryRepository
import com.amwolfstein.sistrum.library.storage.SistrumStorage
import com.amwolfstein.sistrum.player.MaxPlaybackQueueSize
import com.amwolfstein.sistrum.ui.components.homeTrackSectionHeight
import com.amwolfstein.sistrum.ui.components.homeTrackSectionRowHeight
import com.amwolfstein.sistrum.ui.components.homeTrackSectionRows
import com.amwolfstein.sistrum.ui.screens.HomeUiState
import com.amwolfstein.sistrum.ui.screens.SortOrder
import com.amwolfstein.sistrum.ui.screens.TrackSortOption
import com.amwolfstein.sistrum.ui.screens.TrackTableOptions
import com.amwolfstein.sistrum.ui.screens.collectionPlaybackRequestFor
import com.amwolfstein.sistrum.ui.screens.playbackRequestFor
import com.amwolfstein.sistrum.ui.screens.sortTracks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class LibraryTracksViewModelTest {
    @Test
    fun homeSectionsUseListeningHistoryForKeepListeningOrderingAndLimit() =
        runBlocking {
            val root = File(System.getProperty("java.io.tmpdir"), "sistrum-home-${System.nanoTime()}").apply { mkdirs() }
            val storage = SistrumStorage(RuntimeEnvironment.getApplication(), root, false, Dispatchers.IO)
            try {
                storage.start()
                val library = LocalLibraryRepository(storage.database)
                val ids =
                    (1..30).map { index ->
                        val value =
                            LibraryPolicy.build(
                                MetadataRead(
                                    track = Track(path = "/Music/$index.flac", title = "Track $index", rawArtistNames = "Artist", mtime = 1),
                                    album = Album(title = "Album"),
                                ),
                                LibrarySettings(),
                                Md5LibraryIdentity::id,
                            )
                        library.persist(value)
                        storage.database.openHelper.writableDatabase.execSQL(
                            "UPDATE tracks SET play_count=?, updated_at=? WHERE id=?",
                            arrayOf<Any>(if (index == 1) 0 else index, "2026-01-%02dT00:00:00Z".format(index), value.track.id),
                        )
                        value.track.id
                    }

                val home = library.homeOverview()

                assertEquals(28, home.recentlyPlayed.size)
                assertEquals(ids.last(), home.recentlyPlayed.first().id)
                assertFalse(home.recentlyPlayed.any { it.id == ids.first() })
                assertEquals(ids.last(), home.mostListened.first().id)
                assertEquals(ids.first(), home.leastListened.first().id)
                assertEquals(28, home.leastListened.size)
            } finally {
                storage.close()
                root.deleteRecursively()
            }
        }

    @Test
    fun homeSectionsUseOnlyTheRowsTheirTracksNeed() {
        assertEquals(1, homeTrackSectionRows(1))
        assertEquals(2, homeTrackSectionRows(2))
        assertEquals(182.dp, homeTrackSectionHeight(1))
        assertEquals(384.dp, homeTrackSectionHeight(2))
        val row = homeTrackSectionRowHeight(24.dp)
        assertEquals(190.dp, row)
        assertEquals(400.dp, homeTrackSectionHeight(2, row))
    }

    private val sampleTracks =
        listOf(
            LibraryTrack(
                id = "1",
                title = "Charlie",
                artists = "Zebra",
                album = "A1",
                playCount = 10,
                createdAt = "2026-01-01T00:00:00Z",
                sortTitle = "Charlie",
                sortArtists = "Zebra",
            ),
            LibraryTrack(
                id = "2",
                title = "Alpha",
                artists = "Beta",
                album = "A2",
                playCount = 5,
                createdAt = "2026-05-01T00:00:00Z",
                sortTitle = "Alpha",
                sortArtists = "Beta",
            ),
            LibraryTrack(
                id = "3",
                title = "Bravo",
                artists = "Delta",
                album = "A3",
                playCount = 50,
                createdAt = "2025-12-01T00:00:00Z",
                sortTitle = "Bravo",
                sortArtists = "Delta",
            ),
        )

    @Test
    fun initialStateWaitsForTheFirstLibrarySnapshot() {
        assertFalse(HomeUiState().isLoaded)
    }

    @Test
    fun filtersTracksOnlyByLabelsVisibleInTheRow() {
        val track = LibraryTrack(id = "1", title = "Title shown", artists = "Artist shown", album = "Album shown")
        val table = TrackTableOptions()

        assertEquals(listOf(track), table.display(listOf(track), "artist"))
        assertEquals(listOf(track), table.display(listOf(track), "album"))
        assertTrue(table.display(listOf(track), "album", includeAlbum = false).isEmpty())
        assertTrue(table.display(listOf(track), "hidden").isEmpty())
    }

    @Test
    fun sortsByNameAscending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.Name, SortOrder.Ascending)
        assertEquals(listOf("Alpha", "Bravo", "Charlie"), sorted.map { it.title })
    }

    @Test
    fun sortsByNameDescending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.Name, SortOrder.Descending)
        assertEquals(listOf("Charlie", "Bravo", "Alpha"), sorted.map { it.title })
    }

    @Test
    fun usesCanonicalTrackAndArtistSortKeysInsteadOfDisplayLabels() {
        val tracks =
            listOf(
                LibraryTrack(id = "1", title = "Zulu", artists = "Zulu Artist", sortTitle = "Alpha", sortArtists = "Beta"),
                LibraryTrack(id = "2", title = "Alpha", artists = "Alpha Artist", sortTitle = "Zulu", sortArtists = "Alpha"),
            )

        assertEquals(listOf("Zulu", "Alpha"), sortTracks(tracks, TrackSortOption.Name, SortOrder.Ascending).map { it.title })
        assertEquals(
            listOf("Alpha Artist", "Zulu Artist"),
            sortTracks(tracks, TrackSortOption.Artist, SortOrder.Ascending).map { it.artists },
        )
    }

    @Test
    fun sortsByArtistAscending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.Artist, SortOrder.Ascending)
        assertEquals(listOf("Beta", "Delta", "Zebra"), sorted.map { it.artists })
    }

    @Test
    fun sortsByArtistDescending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.Artist, SortOrder.Descending)
        assertEquals(listOf("Zebra", "Delta", "Beta"), sorted.map { it.artists })
    }

    @Test
    fun sortsByPlayCountAscending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.PlayCount, SortOrder.Ascending)
        assertEquals(listOf(5, 10, 50), sorted.map { it.playCount })
    }

    @Test
    fun sortsByPlayCountDescending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.PlayCount, SortOrder.Descending)
        assertEquals(listOf(50, 10, 5), sorted.map { it.playCount })
    }

    @Test
    fun sortsByDateAddedAscending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.DateAdded, SortOrder.Ascending)
        assertEquals(listOf("2025-12-01T00:00:00Z", "2026-01-01T00:00:00Z", "2026-05-01T00:00:00Z"), sorted.map { it.createdAt })
    }

    @Test
    fun sortsByDateAddedDescending() {
        val sorted = sortTracks(sampleTracks, TrackSortOption.DateAdded, SortOrder.Descending)
        assertEquals(listOf("2026-05-01T00:00:00Z", "2026-01-01T00:00:00Z", "2025-12-01T00:00:00Z"), sorted.map { it.createdAt })
    }

    @Test
    fun sortsBySyncedMetadataInBothDirections() {
        val tracks =
            listOf(
                sampleTracks[0].copy(
                    duration = 120,
                    albumSortTitle = "Zulu",
                    releaseDate = "2020",
                    originalDate = "2019",
                    discNumber = 1,
                    trackNumber = 12,
                    rawAlbumArtistNames = "Beta",
                    rawComposerNames = "Alpha",
                ),
                sampleTracks[1].copy(
                    duration = 30,
                    releaseDate = "2020-01",
                    originalDate = "2018-02",
                    discNumber = 2,
                    trackNumber = 2,
                    rawAlbumArtistNames = "Alpha",
                    rawComposerNames = "Zulu",
                ),
                sampleTracks[2].copy(
                    album = "Beta",
                    releaseDate = "2019-04-25",
                    trackNumber = 10,
                    rawComposerNames = "Beta",
                ),
            )
        val expected =
            mapOf(
                TrackSortOption.Duration to listOf("3", "2", "1"),
                TrackSortOption.Album to listOf("2", "3", "1"),
                TrackSortOption.ReleaseDate to listOf("3", "1", "2"),
                TrackSortOption.OriginalDate to listOf("2", "1", "3"),
                TrackSortOption.DiscNumber to listOf("3", "1", "2"),
                TrackSortOption.TrackNumber to listOf("2", "3", "1"),
                TrackSortOption.AlbumArtist to listOf("2", "1", "3"),
                TrackSortOption.Composer to listOf("1", "3", "2"),
            )
        expected.forEach { (option, ids) ->
            assertEquals(option.name, ids, sortTracks(tracks, option, SortOrder.Ascending).map { it.id })
            assertEquals(option.name, ids.reversed(), sortTracks(tracks, option, SortOrder.Descending).map { it.id })
        }
        // Desktop compares only the year, and equal years keep the library order both ways.
        assertEquals(listOf("3", "1", "2"), sortTracks(tracks, TrackSortOption.Year, SortOrder.Ascending).map { it.id })
        assertEquals(listOf("1", "2", "3"), sortTracks(tracks, TrackSortOption.Year, SortOrder.Descending).map { it.id })
    }

    @Test
    fun yearFallsBackToOriginalDateThenAlbumReleaseDate() {
        val tracks =
            listOf(
                sampleTracks[0].copy(releaseDate = "2021-06", originalDate = "1980", albumReleaseDate = "1970"),
                sampleTracks[1].copy(originalDate = "2010", albumReleaseDate = "1960"),
                sampleTracks[2].copy(albumReleaseDate = "2000-05-15"),
            )

        assertEquals(listOf("3", "2", "1"), sortTracks(tracks, TrackSortOption.Year, SortOrder.Ascending).map { it.id })
    }

    @Test
    fun dateSortsPreferTrackDatesAndFallBackToAlbumDates() {
        val tracks =
            listOf(
                sampleTracks[0].copy(releaseDate = "2021-06", originalDate = "1980", albumReleaseDate = "1970"),
                sampleTracks[1].copy(originalDate = "2010", albumReleaseDate = "1960"),
                sampleTracks[2].copy(albumReleaseDate = "2000-05-15", albumOriginalDate = "1990-09"),
                sampleTracks[0].copy(id = "4", releaseDate = "2005-12", albumOriginalDate = "1970"),
                sampleTracks[0].copy(id = "5", albumReleaseDate = "2015"),
            )

        assertEquals(listOf("3", "4", "2", "5", "1"), sortTracks(tracks, TrackSortOption.ReleaseDate, SortOrder.Ascending).map { it.id })
        assertEquals(listOf("1", "3", "4", "2", "5"), sortTracks(tracks, TrackSortOption.OriginalDate, SortOrder.Ascending).map { it.id })
    }

    @Test
    fun keepsUnknownDatesNewestFirstThenByTitleInBothDirections() {
        val sameDate = "2026-05-01T00:00:00.123Z"
        val tracks =
            listOf(
                sampleTracks[0].copy(createdAt = "2026-05-01T00:00:00Z"),
                sampleTracks[1].copy(createdAt = sameDate),
                sampleTracks[2].copy(createdAt = sameDate, sortTitle = ""),
                sampleTracks[0].copy(id = "old-release", releaseDate = "1999"),
                sampleTracks[1].copy(id = "new-release", originalDate = "2020"),
            )

        for (option in listOf(TrackSortOption.Year, TrackSortOption.ReleaseDate, TrackSortOption.OriginalDate)) {
            assertEquals(
                option.name,
                listOf("2", "3", "1", "old-release", "new-release"),
                sortTracks(tracks, option, SortOrder.Ascending).map { it.id },
            )
            assertEquals(
                option.name,
                listOf("new-release", "old-release", "2", "3", "1"),
                sortTracks(tracks, option, SortOrder.Descending).map { it.id },
            )
        }
    }

    @Test
    fun clickedTrackBuildsQueueFromVisibleSortedOrder() {
        val request = playbackRequestFor(sampleTracks, "2")

        requireNotNull(request)
        assertEquals(listOf("1", "2", "3"), request.trackIds)
        assertEquals(1, request.startIndex)
    }

    @Test
    fun clickedRecentlyAddedTrackBuildsQueueFromRecentOrder() {
        val recentTracks = listOf(sampleTracks[1], sampleTracks[0], sampleTracks[2])

        val request = requireNotNull(playbackRequestFor(recentTracks, "1"))

        assertEquals(listOf("2", "1", "3"), request.trackIds)
        assertEquals(1, request.startIndex)
    }

    @Test
    fun recentTracksLimitsTo50AndSortsByCreatedAtDescending() {
        val manyTracks =
            (1..60).map { index ->
                LibraryTrack(
                    id = "t$index",
                    title = "Track $index",
                    artists = "Artist $index",
                    album = "Album",
                    createdAt = String.format("2026-01-%02dT00:00:00Z", (index % 28) + 1),
                    sortTitle = "Track $index",
                )
            }
        val recent =
            manyTracks
                .sortedWith(
                    compareByDescending<LibraryTrack> { it.createdAt }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.sortTitle }.thenBy {
                        it.id
                    },
                ).take(50)

        assertEquals(50, recent.size)
        assertEquals(
            recent
                .sortedWith(
                    compareByDescending<LibraryTrack> { it.createdAt }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.sortTitle }.thenBy {
                        it.id
                    },
                ),
            recent,
        )
    }

    @Test
    fun collectionPlayUsesTheFirstThousandDistinctVisibleTracks() {
        val request = requireNotNull(collectionPlaybackRequestFor((1..1_200).map { "track-$it" }, shuffle = false))

        assertEquals(MaxPlaybackQueueSize, request.trackIds.size)
        assertEquals((1..1_000).map { "track-$it" }, request.trackIds)
        assertEquals(0, request.startIndex)
    }

    @Test
    fun collectionShuffleSamplesThousandDistinctTracksFromTheFullCollection() {
        val request =
            requireNotNull(
                collectionPlaybackRequestFor((1..1_200).map { "track-$it" }, shuffle = true, random = Random(1)),
            )

        assertEquals(MaxPlaybackQueueSize, request.trackIds.size)
        assertEquals(request.trackIds.size, request.trackIds.distinct().size)
        assertTrue(request.trackIds.any { it.removePrefix("track-").toInt() > MaxPlaybackQueueSize })
    }

    @Test
    fun collectionPlaybackDoesNotCreateAnEmptyRequest() {
        assertNull(collectionPlaybackRequestFor(emptyList(), shuffle = false))
    }
}
