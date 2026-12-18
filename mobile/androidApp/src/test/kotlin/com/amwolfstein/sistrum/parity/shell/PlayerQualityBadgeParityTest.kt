package com.amwolfstein.sistrum.parity.shell

import com.amwolfstein.sistrum.R
import com.amwolfstein.sistrum.domain.Track
import com.amwolfstein.sistrum.ui.components.TrackAudioQuality
import com.amwolfstein.sistrum.ui.components.trackAudioQuality
import com.amwolfstein.sistrum.ui.components.trackInfoValues
import com.amwolfstein.sistrum.ui.screens.toLibraryTrack
import org.junit.Assert.assertEquals
import org.junit.Test

/** The player badge and track info read the display DTO built from a local track. */
class PlayerQualityBadgeParityTest {
    private fun quality(
        format: String,
        codec: String,
        bitDepth: Int,
        sampleRate: Int,
    ) = trackAudioQuality(
        Track(id = "t", format = format, codec = codec, bitDepth = bitDepth, sampleRate = sampleRate)
            .toLibraryTrack(artworkPath = null),
    )

    @Test
    fun localTrackKeepsTheQualityOfItsFile() {
        assertEquals(TrackAudioQuality.Lossy, quality("mp3", "mp3", 0, 44_100))
        assertEquals(TrackAudioQuality.Lossy, quality("m4a", "aac", 0, 44_100))
        assertEquals(TrackAudioQuality.Lossless, quality("m4a", "alac", 16, 44_100))
        assertEquals(TrackAudioQuality.Lossless, quality("flac", "flac", 16, 48_000))
        assertEquals(TrackAudioQuality.HiRes, quality("flac", "flac", 24, 96_000))
        assertEquals(TrackAudioQuality.Dsd, quality("dsf", "dsd", 1, 2_822_400))
    }

    @Test
    fun localTrackInfoShowsTheFileDetails() {
        val track =
            Track(
                id = "t",
                format = "flac",
                codec = "flac",
                bitDepth = 24,
                sampleRate = 96_000,
                bitrate = 2_900,
                fileSize = 1_048_576,
            ).toLibraryTrack(artworkPath = null)
        val values = trackInfoValues(track).associate { it.labelRes to it.value }

        assertEquals("FLAC", values[R.string.track_info_format])
        assertEquals("FLAC", values[R.string.track_info_codec])
        assertEquals("96 kHz", values[R.string.track_info_sample_rate])
        assertEquals("24-bit", values[R.string.track_info_bit_depth])
        assertEquals("2900 kbps", values[R.string.track_info_bitrate])
        assertEquals("1.0 MB", values[R.string.track_info_file_size])
    }
}
