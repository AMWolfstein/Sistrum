package me.misa198.airmedy.player

import me.misa198.airmedy.lyrics.Lyric

/**
 * Desktop `PlaybackService.selectLyrics`: cancel the older load before the save, publish only after
 * a successful save, and finish the cancelled load as failed when the save throws.
 */
internal suspend fun selectPlaybackLyrics(
    trackId: String,
    lyric: Lyric,
    save: suspend () -> Unit,
) {
    PlaybackService.beginSelectedLyrics(trackId)
    try {
        save()
        PlaybackService.publishSelectedLyrics(trackId, lyric)
    } catch (error: Exception) {
        PlaybackService.finishSelectedLyricsFailure(trackId)
        throw error
    }
}
