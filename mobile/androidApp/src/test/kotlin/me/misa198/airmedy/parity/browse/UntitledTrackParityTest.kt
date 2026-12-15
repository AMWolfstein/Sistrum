package me.misa198.airmedy.parity.browse

import me.misa198.airmedy.domain.Track
import me.misa198.airmedy.ui.screens.toLibraryTrack
import org.junit.Assert.assertEquals
import org.junit.Test

/** A file without tags is listed by its file name, as the desktop lists it. */
class UntitledTrackParityTest {
    private fun title(title: String, path: String) =
        Track(id = "t", title = title, path = path).toLibraryTrack(artworkPath = null).title

    @Test
    fun untitledTrackShowsItsFileName() {
        assertEquals("tone.dsf", title("", "/storage/emulated/0/Music/tone.dsf"))
    }

    @Test
    fun taggedTrackKeepsItsTitle() {
        assertEquals("Song", title("Song", "/storage/emulated/0/Music/tone.flac"))
    }
}
