package me.misa198.airmedy.sync

import me.misa198.airmedy.library.model.trackDisplayArtists
import me.misa198.airmedy.library.model.trackDisplayTitle
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryTrackMetadataFallbackTest {
    @Test
    fun usesUnknownLabelsWhenTrackMetadataIsBlank() {
        assertEquals("Unknown song", trackDisplayTitle("  "))
        assertEquals("Unknown artist", trackDisplayArtists(" "))
    }
}
