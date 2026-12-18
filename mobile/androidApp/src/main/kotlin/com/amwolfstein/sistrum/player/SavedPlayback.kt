package com.amwolfstein.sistrum.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.amwolfstein.sistrum.SistrumApplication
import com.amwolfstein.sistrum.library.storage.StorageStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import com.amwolfstein.sistrum.logging.SistrumLog as Log

/** The saved last track, read without starting the player or opening audio. */
internal data class SavedPlayback(
    val session: PlaybackSession,
    val trackId: String?,
    val item: PlaybackItem?,
)

private const val StorageWaitMs = 5_000L

/** Null means it could not be verified. A null [SavedPlayback.item] means the track did not resolve. */
internal suspend fun loadSavedPlayback(context: Context): SavedPlayback? =
    try {
        readSavedPlayback(context)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(PlaybackLogTag, "Unable to read the saved playback", error)
        null
    }

private suspend fun readSavedPlayback(context: Context): SavedPlayback? {
    val application = context.applicationContext
    val sistrum = application as? SistrumApplication
    if (sistrum != null) {
        withTimeoutOrNull(StorageWaitMs) { sistrum.storage.status.first { it != StorageStatus.Loading } }
            ?: return null
    }
    val session = PlaybackSessionStore(application).load() ?: return SavedPlayback(PlaybackSession(), null, null)
    val trackId = session.queue.currentTrackId ?: session.trackId
    return SavedPlayback(session, trackId, trackId?.let { AndroidPlaybackRuntime.controller().resolve(it) })
}

/** A cover decoded near [sizePx], for surfaces that send bitmaps across processes. */
internal fun decodeSampledArtwork(
    path: String?,
    sizePx: Int,
): Bitmap? {
    if (path.isNullOrBlank()) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= sizePx && bounds.outHeight / (sample * 2) >= sizePx) sample *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}
