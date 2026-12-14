package me.misa198.airmedy.player

import android.content.Context
import android.content.Intent
import me.misa198.airmedy.logging.AirmedyLog as Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Android-only command boundary for the future UI. It deliberately does not
 * expose a platform decoder or a MediaCodec fallback.
 */
internal class PlaybackController(
    private val context: Context,
    private val resolver: PlaybackItemResolver,
) {
    val state: StateFlow<PlaybackState> get() = PlaybackService.state
    val queue: StateFlow<PlaybackQueueSnapshot> get() = PlaybackService.queueState
    val lyrics: Flow<PlaybackLyricsState> =
        combine(PlaybackService.state, PlaybackService.lyricsState, ::visiblePlaybackLyrics).distinctUntilChanged()
    val artworkCrossfade: StateFlow<ArtworkCrossfadeTransition?> get() = PlaybackService.artworkCrossfade
    val moodRadioActive: StateFlow<Boolean> get() = PlaybackService.moodRadioActive
    val crossfadeSeconds: Flow<Int> get() = PlaybackService.crossfadeSeconds
    val maxQueueSize: StateFlow<Int> get() = PlaybackService.maxQueueSize

    fun play(request: PlaybackRequest) {
        val bounded = boundedPlayRequest(request, shuffled = false)
        Log.d(PlaybackLogTag, "Queue play requested size=${bounded.trackIds.size} startIndex=${bounded.startIndex} startId=${bounded.trackIds[bounded.startIndex]}")
        context.startForegroundService(
            PlaybackService.intent(context, PlaybackService.ActionPlay)
            .putExtra(PlaybackService.TrackIdsExtra, bounded.trackIds.toTypedArray())
            .putExtra(PlaybackService.StartIndexExtra, bounded.startIndex),
        )
    }

    fun pause() = command(PlaybackService.ActionPause)
    fun resume() = command(PlaybackService.ActionResume)
    fun stop() = command(PlaybackService.ActionStop)
    fun clearQueue() = command(PlaybackService.ActionClearQueue)
    fun next() = command(PlaybackService.ActionNext)
    fun previous() = command(PlaybackService.ActionPrevious)
    fun shuffle(request: PlaybackRequest) {
        val bounded = boundedPlayRequest(request, shuffled = true)
        context.startForegroundService(
            PlaybackService.intent(context, PlaybackService.ActionShuffle)
                .putExtra(PlaybackService.TrackIdsExtra, bounded.trackIds.toTypedArray())
                .putExtra(PlaybackService.StartIndexExtra, bounded.startIndex),
        )
    }
    fun setShuffle(enabled: Boolean) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionSetShuffle).putExtra(PlaybackService.EnabledExtra, enabled),
    )
    fun setRepeatMode(mode: RepeatMode) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionSetRepeat).putExtra(PlaybackService.RepeatModeExtra, mode.name),
    )
    fun playNext(trackId: String) = playNext(listOf(trackId))
    fun playNext(trackIds: List<String>) = tracksCommand(PlaybackService.ActionPlayNext, trackIds)
    fun append(trackIds: List<String>) = tracksCommand(PlaybackService.ActionAppend, trackIds)
    fun startMoodRadio(seedTrackId: String) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionStartMoodRadio).putExtra(PlaybackService.TrackIdExtra, seedTrackId),
    )
    fun selectQueueTrack(trackId: String) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionSelect).putExtra(PlaybackService.TrackIdExtra, trackId),
    )
    fun removeFromQueue(trackId: String) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionRemove).putExtra(PlaybackService.TrackIdExtra, trackId),
    )
    fun setVolume(volume: Float) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionSetVolume)
            .putExtra(PlaybackService.VolumeExtra, volume.coerceIn(0f, 1f)),
    )
    fun setMuted(muted: Boolean) = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionSetMuted).putExtra(PlaybackService.EnabledExtra, muted),
    )
    fun playAlbum(albumId: String, shuffled: Boolean, selectedTrackId: String? = null) {
        val intent = PlaybackService.intent(context, PlaybackService.ActionPlayAlbum)
            .putExtra(PlaybackService.AlbumIdExtra, albumId)
            .putExtra(PlaybackService.ShuffledExtra, shuffled)
        selectedTrackId?.let { intent.putExtra(PlaybackService.TrackIdExtra, it) }
        context.startForegroundService(intent)
    }
    fun playArtist(artistId: String, selectedTrackId: String? = null) =
        playCollection(PlaybackCollectionKind.Artist, artistId, selectedTrackId)
    fun playGenre(genreId: String, selectedTrackId: String? = null) =
        playCollection(PlaybackCollectionKind.Genre, genreId, selectedTrackId)
    fun playComposer(composerId: String, selectedTrackId: String? = null) =
        playCollection(PlaybackCollectionKind.Composer, composerId, selectedTrackId)
    fun shuffleLibrary() = context.startForegroundService(
        PlaybackService.intent(context, PlaybackService.ActionShuffleLibrary),
    )
    private fun playCollection(kind: PlaybackCollectionKind, id: String, selectedTrackId: String?) {
        val intent = PlaybackService.intent(context, PlaybackService.ActionPlayCollection)
            .putExtra(PlaybackService.CollectionKindExtra, kind.raw)
            .putExtra(PlaybackService.CollectionIdExtra, id)
        selectedTrackId?.let { intent.putExtra(PlaybackService.TrackIdExtra, it) }
        context.startForegroundService(intent)
    }
    fun reorderQueue(trackIds: List<String>) = tracksCommand(PlaybackService.ActionReorder, trackIds)
    fun seekTo(positionMs: Long) {
        val intent = PlaybackService.intent(context, PlaybackService.ActionSeek)
            .putExtra(PlaybackService.PositionMsExtra, positionMs)
        state.value.trackIdOrNull()?.let { intent.putExtra(PlaybackService.TrackIdExtra, it) }
        context.startForegroundService(intent)
    }
    /**
     * A preference edit must not start the media foreground service: when no
     * track is playing it has no notification to promote within Android's
     * foreground-service deadline. A running service observes this DataStore
     * value and resyncs its preload itself.
     */
    fun setCrossfadeSeconds(seconds: Int) {
        val clamped = clampCrossfadeSeconds(seconds)
        CoroutineScope(Dispatchers.IO).launch {
            PlaybackPreferences(context).setCrossfadeSeconds(clamped)
        }
    }

    fun setBlendArtworkDuringCrossfade(enabled: Boolean) {
        CoroutineScope(Dispatchers.IO).launch {
            PlaybackPreferences(context).setBlendArtworkDuringCrossfade(enabled)
        }
    }

    /** Persisted like the desktop session; a running service applies it without a foreground start. */
    fun setMaxQueueSize(size: Int) {
        CoroutineScope(Dispatchers.IO).launch {
            PlaybackPreferences(context).setMaxQueueSize(size)
        }
    }

    internal suspend fun resolve(trackId: String): PlaybackItem? = resolver.resolve(trackId)

    private fun command(action: String) = context.startForegroundService(PlaybackService.intent(context, action))
    private fun tracksCommand(action: String, trackIds: List<String>) = context.startForegroundService(
        PlaybackService.intent(context, action)
            .putExtra(PlaybackService.TrackIdsExtra, trackIds.take(MaxCommandTracks).toTypedArray()),
    )
}
