package com.amwolfstein.sistrum.player

import com.amwolfstein.sistrum.lyrics.Lyric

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

/**
 * Desktop Find Lyrics order: publish the selection first, then run the optional sidecar export.
 * Returns true when the export failed; that failure must not mark the saved selection as failed.
 */
internal suspend fun selectPlaybackLyricsAndExport(
    trackId: String,
    lyric: Lyric,
    save: suspend () -> Unit,
    export: (suspend () -> Unit)?,
): Boolean {
    selectPlaybackLyrics(trackId, lyric, save)
    if (export == null) return false
    return try {
        export()
        false
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        true
    }
}
