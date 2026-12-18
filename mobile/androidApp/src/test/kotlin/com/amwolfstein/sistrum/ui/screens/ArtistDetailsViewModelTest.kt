package com.amwolfstein.sistrum.ui.screens

import com.amwolfstein.sistrum.library.model.LibraryAlbum
import com.amwolfstein.sistrum.library.model.LibraryArtist
import com.amwolfstein.sistrum.library.model.LibraryTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistDetailsViewModelTest {
    // The name is pinned by the M001 baseline gate; desktop orders by year, then display title.
    @Test
    fun detailsSortAlbumsByCanonicalSortTitleAndTracksByDiscThenTrackNumber() {
        val state =
            ArtistDetailsUiState(
                allArtists = listOf(LibraryArtist("artist", "Artist")),
                allAlbums =
                    listOf(
                        LibraryAlbum("z", "Alpha", "Artist", sortTitle = "Zulu", sortArtist = "Zulu Artist"),
                        LibraryAlbum("a", "Zulu", "Artist", sortTitle = "Alpha", sortArtist = "Alpha Artist"),
                    ),
                tracks =
                    listOf(
                        track("z-two", "z", disc = 1, number = 2, order = 2),
                        track("a-missing", "a", order = 0),
                        track("z-one", "z", disc = 1, number = 1, order = 1),
                        track("a-one", "a", disc = 1, number = 1, order = 1),
                        LibraryTrack("other", "Other", "Other", albumId = "a", metadataJson = metadata("other")),
                    ),
            )

        val details = artistDetailsUiStateFor(state, "artist")

        assertEquals(listOf("z", "a"), details.albums.map { it.id })
        assertEquals(listOf("z-one", "z-two", "a-missing", "a-one"), details.tracks.map { it.id })
    }

    @Test
    fun detailsUseCanonicalArtistIdsRatherThanDisplayNames() {
        val state =
            ArtistDetailsUiState(
                allArtists = listOf(LibraryArtist("artist", "Shared Name")),
                allAlbums = listOf(LibraryAlbum("album", "Album")),
                tracks =
                    listOf(
                        LibraryTrack("match", "Match", "Shared Name", albumId = "album", metadataJson = metadata("artist")),
                        LibraryTrack("different", "Different", "Shared Name", albumId = "album", metadataJson = metadata("another")),
                    ),
            )

        assertEquals(listOf("match"), artistDetailsUiStateFor(state, "artist").tracks.map { it.id })
    }

    // The page draws the derived state, so it must still know the artist is in the library.
    @Test
    fun openedLibraryArtistStillOffersArtworkEditing() {
        val state = ArtistDetailsUiState(allArtists = listOf(LibraryArtist("artist", "Artist")))

        assertEquals(true, canEditArtistArtwork(artistDetailsUiStateFor(state, "artist"), "artist"))
        assertEquals(false, canEditArtistArtwork(artistDetailsUiStateFor(state, "missing"), "missing"))
    }

    private fun track(
        id: String,
        albumId: String,
        disc: Int = 0,
        number: Int = 0,
        order: Int,
    ): LibraryTrack =
        LibraryTrack(
            id,
            id,
            "Artist",
            albumId = albumId,
            discNumber = disc,
            trackNumber = number,
            syncOrder = order,
            metadataJson = metadata("artist"),
        )

    private fun metadata(artistId: String): String = "{\"artists\":[{\"id\":\"$artistId\"}]}"
}
